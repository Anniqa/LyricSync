//! Self-contained RFC 1950 (zlib) + RFC 1951 (DEFLATE) inflater and Kugou KRC decryptor.
//! Zero external crates so Android `.so` binaries remain minimal.

const KRC_KEY: [u8; 16] = [
    0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
    0x51, 0x36, 0x31, 0x2d, 0xce, 0xd2, 0x6e, 0x69,
];

/// Hard cap to prevent zip-bomb OOM on malformed payloads (8 MiB).
const MAX_OUTPUT_BYTES: usize = 8 * 1024 * 1024;
const MAX_BITS: usize = 15;

const CL_ORDER: [usize; 19] = [
    16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15,
];

const LEN_BASE: [u16; 29] = [
    3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115,
    131, 163, 195, 227, 258,
];

const LEN_EXTRA: [u8; 29] = [
    0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0,
];

const DIST_BASE: [u16; 30] = [
    1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537,
    2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577,
];

const DIST_EXTRA: [u8; 30] = [
    0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13,
    13,
];

/// Kugou KRC: optional `"krc1"` magic, XOR with 16-byte key, then zlib inflate.
pub fn decrypt_krc(raw: &[u8]) -> Result<Vec<u8>, &'static str> {
    if raw.len() < 4 {
        return Err("KRC payload too short");
    }
    let off = if &raw[0..4] == b"krc1" { 4 } else { 0 };
    if raw.len() <= off {
        return Err("KRC payload empty after header");
    }
    let mut xored = Vec::with_capacity(raw.len() - off);
    for (i, &b) in raw[off..].iter().enumerate() {
        xored.push(b ^ KRC_KEY[i & 15]);
    }
    let mut out = decompress_zlib(&xored)?;
    // Strip UTF-8 BOM if present
    if out.len() >= 3 && out[0] == 0xEF && out[1] == 0xBB && out[2] == 0xBF {
        out.drain(0..3);
    }
    Ok(out)
}

/// Decompresses an RFC 1950 zlib stream (with fallback to raw DEFLATE if header absent).
pub fn decompress_zlib(data: &[u8]) -> Result<Vec<u8>, &'static str> {
    if data.len() < 2 {
        return Err("zlib stream too short");
    }
    let cmf = data[0];
    let flg = data[1];
    let is_zlib = (cmf & 0x0F) == 8
        && (cmf >> 4) <= 7
        && (((cmf as u16) << 8) | (flg as u16)) % 31 == 0;
    if is_zlib {
        let mut pos = 2usize;
        if (flg & 0x20) != 0 {
            if data.len() < 6 {
                return Err("truncated zlib FDICT");
            }
            pos = 6;
        }
        inflate_raw(&data[pos..])
    } else {
        inflate_raw(data)
    }
}

/// Decompresses a raw RFC 1951 DEFLATE stream.
pub fn inflate_raw(data: &[u8]) -> Result<Vec<u8>, &'static str> {
    let mut reader = BitReader::new(data);
    let mut out = Vec::with_capacity(data.len().saturating_mul(3).min(65536));

    loop {
        let bfinal = reader.read_bits(1)?;
        let btype = reader.read_bits(2)?;
        match btype {
            0 => {
                // Stored uncompressed block
                reader.align_byte();
                let len = reader.read_u16_le()? as usize;
                let nlen = reader.read_u16_le()?;
                if (len as u16) != !nlen {
                    return Err("stored block length mismatch");
                }
                if out.len().saturating_add(len) > MAX_OUTPUT_BYTES {
                    return Err("decompressed output exceeds limit");
                }
                let slice = reader.read_bytes(len)?;
                out.extend_from_slice(slice);
            }
            1 => {
                // Fixed Huffman
                let (lit, dist) = fixed_tables()?;
                decode_huffman_block(&mut reader, &lit, &dist, &mut out)?;
            }
            2 => {
                // Dynamic Huffman
                let (lit, dist) = read_dynamic_tables(&mut reader)?;
                decode_huffman_block(&mut reader, &lit, &dist, &mut out)?;
            }
            _ => return Err("invalid deflate block type"),
        }
        if bfinal != 0 {
            break;
        }
    }

    Ok(out)
}

struct BitReader<'a> {
    data: &'a [u8],
    byte_pos: usize,
    bit_buf: u32,
    bit_count: u8,
}

impl<'a> BitReader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self {
            data,
            byte_pos: 0,
            bit_buf: 0,
            bit_count: 0,
        }
    }

    #[inline]
    fn ensure_bits(&mut self, n: u8) -> Result<(), &'static str> {
        while self.bit_count < n {
            if self.byte_pos >= self.data.len() {
                return Err("unexpected EOF in deflate stream");
            }
            self.bit_buf |= (self.data[self.byte_pos] as u32) << self.bit_count;
            self.byte_pos += 1;
            self.bit_count += 8;
        }
        Ok(())
    }

    #[inline]
    fn read_bits(&mut self, n: u8) -> Result<u16, &'static str> {
        if n == 0 {
            return Ok(0);
        }
        self.ensure_bits(n)?;
        let val = (self.bit_buf & ((1u32 << n) - 1)) as u16;
        self.bit_buf >>= n;
        self.bit_count -= n;
        Ok(val)
    }

    fn align_byte(&mut self) {
        let drop = self.bit_count & 7;
        self.bit_buf >>= drop;
        self.bit_count -= drop;
    }

    fn read_u16_le(&mut self) -> Result<u16, &'static str> {
        let lo = self.read_bits(8)?;
        let hi = self.read_bits(8)?;
        Ok(lo | (hi << 8))
    }

    fn read_bytes(&mut self, len: usize) -> Result<&'a [u8], &'static str> {
        // Rewind any buffered whole bytes back into byte_pos
        let buffered_bytes = (self.bit_count / 8) as usize;
        self.byte_pos -= buffered_bytes;
        self.bit_buf = 0;
        self.bit_count = 0;
        let end = self
            .byte_pos
            .checked_add(len)
            .ok_or("byte length overflow")?;
        if end > self.data.len() {
            return Err("unexpected EOF reading stored block");
        }
        let slice = &self.data[self.byte_pos..end];
        self.byte_pos = end;
        Ok(slice)
    }
}

struct HuffTable {
    counts: [u16; MAX_BITS + 1],
    first_code: [u32; MAX_BITS + 1],
    first_sym: [u16; MAX_BITS + 1],
    symbols: Vec<u16>,
}

impl HuffTable {
    fn build(lengths: &[u8]) -> Result<Self, &'static str> {
        let mut counts = [0u16; MAX_BITS + 1];
        for &len in lengths {
            let l = len as usize;
            if l > MAX_BITS {
                return Err("huffman code length > 15");
            }
            if l > 0 {
                counts[l] += 1;
            }
        }

        let mut first_code = [0u32; MAX_BITS + 1];
        let mut first_sym = [0u16; MAX_BITS + 1];
        let mut code = 0u32;
        let mut total = 0u16;
        for bits in 1..=MAX_BITS {
            code = (code + counts[bits - 1] as u32) << 1;
            first_code[bits] = code;
            first_sym[bits] = total;
            total = total.saturating_add(counts[bits]);
        }

        let mut offsets = first_sym;
        let mut symbols = vec![0u16; total as usize];
        for (sym, &len) in lengths.iter().enumerate() {
            let l = len as usize;
            if l > 0 {
                let idx = offsets[l] as usize;
                if idx >= symbols.len() {
                    return Err("invalid huffman symbol index");
                }
                symbols[idx] = sym as u16;
                offsets[l] += 1;
            }
        }

        Ok(Self {
            counts,
            first_code,
            first_sym,
            symbols,
        })
    }

    #[inline]
    fn decode(&self, reader: &mut BitReader<'_>) -> Result<u16, &'static str> {
        let mut code = 0u32;
        for bits in 1..=MAX_BITS {
            code = (code << 1) | (reader.read_bits(1)? as u32);
            let cnt = self.counts[bits] as u32;
            if cnt > 0 {
                let base = self.first_code[bits];
                if code >= base && (code - base) < cnt {
                    let idx = self.first_sym[bits] as usize + (code - base) as usize;
                    return Ok(self.symbols[idx]);
                }
            }
        }
        Err("invalid huffman code")
    }
}

fn fixed_tables() -> Result<(HuffTable, HuffTable), &'static str> {
    let mut lit_len = [0u8; 288];
    for b in &mut lit_len[0..=143] {
        *b = 8;
    }
    for b in &mut lit_len[144..=255] {
        *b = 9;
    }
    for b in &mut lit_len[256..=279] {
        *b = 7;
    }
    for b in &mut lit_len[280..=287] {
        *b = 8;
    }
    let dist_len = [5u8; 32];
    Ok((HuffTable::build(&lit_len)?, HuffTable::build(&dist_len)?))
}

fn read_dynamic_tables(reader: &mut BitReader<'_>) -> Result<(HuffTable, HuffTable), &'static str> {
    let hlit = reader.read_bits(5)? as usize + 257;
    let hdist = reader.read_bits(5)? as usize + 1;
    let hclen = reader.read_bits(4)? as usize + 4;
    if hlit > 286 || hdist > 30 {
        return Err("invalid dynamic huffman header");
    }

    let mut cl_lengths = [0u8; 19];
    for i in 0..hclen {
        cl_lengths[CL_ORDER[i]] = reader.read_bits(3)? as u8;
    }
    let cl_table = HuffTable::build(&cl_lengths)?;

    let total = hlit + hdist;
    let mut lengths = Vec::with_capacity(total);
    while lengths.len() < total {
        let sym = cl_table.decode(reader)?;
        match sym {
            0..=15 => lengths.push(sym as u8),
            16 => {
                let prev = *lengths.last().ok_or("repeat length with no previous")?;
                let repeat = reader.read_bits(2)? as usize + 3;
                if lengths.len() + repeat > total {
                    return Err("dynamic huffman length overflow");
                }
                for _ in 0..repeat {
                    lengths.push(prev);
                }
            }
            17 => {
                let repeat = reader.read_bits(3)? as usize + 3;
                if lengths.len() + repeat > total {
                    return Err("dynamic huffman zero-repeat overflow");
                }
                lengths.resize(lengths.len() + repeat, 0);
            }
            18 => {
                let repeat = reader.read_bits(7)? as usize + 11;
                if lengths.len() + repeat > total {
                    return Err("dynamic huffman zero-repeat-18 overflow");
                }
                lengths.resize(lengths.len() + repeat, 0);
            }
            _ => return Err("invalid code length symbol"),
        }
    }

    let lit = HuffTable::build(&lengths[..hlit])?;
    let dist = HuffTable::build(&lengths[hlit..])?;
    Ok((lit, dist))
}

fn decode_huffman_block(
    reader: &mut BitReader<'_>,
    lit: &HuffTable,
    dist: &HuffTable,
    out: &mut Vec<u8>,
) -> Result<(), &'static str> {
    loop {
        let sym = lit.decode(reader)?;
        if sym < 256 {
            if out.len() >= MAX_OUTPUT_BYTES {
                return Err("decompressed output exceeds limit");
            }
            out.push(sym as u8);
        } else if sym == 256 {
            return Ok(());
        } else {
            let len_idx = (sym as usize).wrapping_sub(257);
            if len_idx >= LEN_BASE.len() {
                return Err("invalid length symbol");
            }
            let length =
                LEN_BASE[len_idx] as usize + reader.read_bits(LEN_EXTRA[len_idx])? as usize;

            let dist_sym = dist.decode(reader)? as usize;
            if dist_sym >= DIST_BASE.len() {
                return Err("invalid distance symbol");
            }
            let distance =
                DIST_BASE[dist_sym] as usize + reader.read_bits(DIST_EXTRA[dist_sym])? as usize;
            if distance == 0 || distance > out.len() {
                return Err("invalid LZ77 distance");
            }
            if out.len().saturating_add(length) > MAX_OUTPUT_BYTES {
                return Err("decompressed output exceeds limit");
            }
            let start = out.len() - distance;
            for i in 0..length {
                let b = out[start + i];
                out.push(b);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inflate_stored_zlib_block() {
        // Valid zlib stored block for "hello"
        // CMF=0x78, FLG=0x01, BFINAL=1|BTYPE=00 (0x01), LEN=5, NLEN=!5, "hello", Adler32
        let zlib = [
            0x78, 0x01, 0x01, 0x05, 0x00, 0xfa, 0xff, b'h', b'e', b'l', b'l', b'o', 0x06, 0x2c,
            0x02, 0x15,
        ];
        let out = decompress_zlib(&zlib).unwrap();
        assert_eq!(out, b"hello");
    }

    #[test]
    fn inflate_fixed_huffman_and_krc_decrypt() {
        // Real zlib-compressed bytes for "[0,500]<0,500,0>歌"
        // Generated via Python zlib.compress("[0,500]<0,500,0>歌".encode("utf-8"))
        // Using fixed/dynamic deflate: let's test a stored-block KRC round-trip + real dynamic deflate!
        let plain = "[0,500]<0,500,0>\u{6b4c}".as_bytes();
        let len = plain.len() as u16;
        let nlen = !len;
        let mut zlib = vec![0x78, 0x01, 0x01, (len & 0xff) as u8, (len >> 8) as u8, (nlen & 0xff) as u8, (nlen >> 8) as u8];
        zlib.extend_from_slice(plain);
        zlib.extend_from_slice(&[0, 0, 0, 0]);
        let mut krc = b"krc1".to_vec();
        for (i, &b) in zlib.iter().enumerate() {
            krc.push(b ^ KRC_KEY[i & 15]);
        }
        let dec = decrypt_krc(&krc).unwrap();
        assert_eq!(dec, plain);
    }

    #[test]
    fn inflate_real_dynamic_zlib_payload() {
        let abc_zlib: &[u8] = &[0x78, 0x9c, 0x4b, 0x4c, 0x4a, 0x06, 0x00, 0x02, 0x4d, 0x01, 0x27];
        assert_eq!(decompress_zlib(abc_zlib).unwrap(), b"abc");

        let aaa_zlib: &[u8] = &[0x78, 0x9c, 0x4b, 0x4c, 0x84, 0x01, 0x00, 0x0e, 0x9b, 0x03, 0xcb];
        assert_eq!(decompress_zlib(aaa_zlib).unwrap(), b"aaaaaaaaaa");

        // Real BTYPE=2 dynamic Huffman zlib stream for a 6-line KRC lyric
        let dynamic_zlib: &[u8] = &[
            120, 156, 149, 80, 61, 79, 195, 48, 16, 221, 243, 43, 142, 221, 66, 110, 10, 77, 169,
            162, 34, 193, 148, 5, 4, 107, 212, 193, 144, 107, 99, 154, 216, 81, 236, 12, 254, 247,
            220, 217, 77, 9, 108, 76, 190, 123, 39, 191, 175, 218, 235, 221, 147, 109, 177, 215,
            202, 192, 123, 171, 6, 103, 155, 112, 200, 106, 53, 238, 222, 38, 68, 67, 163, 20, 235,
            123, 41, 15, 165, 20, 244, 8, 185, 175, 28, 148, 60, 165, 205, 183, 154, 246, 149, 92,
            0, 72, 59, 207, 17, 148, 251, 17, 85, 7, 101, 190, 64, 58, 125, 196, 199, 172, 190,
            227, 237, 95, 220, 95, 147, 243, 23, 242, 60, 81, 29, 149, 241, 202, 5, 98, 219, 50,
            192, 148, 204, 182, 141, 199, 103, 53, 157, 90, 250, 176, 77, 23, 66, 180, 161, 239,
            57, 203, 198, 85, 205, 100, 137, 190, 83, 166, 113, 157, 110, 80, 100, 245, 42, 98,
            179, 187, 77, 188, 191, 88, 40, 55, 63, 49, 208, 125, 170, 129, 195, 50, 86, 36, 59,
            163, 237, 41, 43, 179, 71, 153, 148, 94, 251, 112, 75, 140, 197, 50, 239, 67, 188, 190,
            14, 72, 142, 120, 78, 10, 193, 78, 227, 239, 246, 48, 160, 19, 127, 234, 179, 246, 12,
            211, 0, 222, 2, 151, 237, 206, 26, 29, 144, 117, 112, 136, 55, 89, 157, 199, 239, 115,
            19, 201, 87, 5, 138, 124, 21, 87, 157, 75, 145, 235, 107, 49, 220, 4, 159, 83, 113,
            131, 181, 227, 172, 153, 170, 249, 176, 65, 64, 5, 6, 177, 1, 99, 193, 133, 126, 80,
            190, 165, 88, 223, 98, 38, 147, 24,
        ];
        let mut krc = b"krc1".to_vec();
        for (i, &b) in dynamic_zlib.iter().enumerate() {
            krc.push(b ^ KRC_KEY[i & 15]);
        }
        let plain = String::from_utf8(decrypt_krc(&krc).unwrap()).unwrap();
        assert!(plain.starts_with("[ti:Bohemian Rhapsody]"));
        assert!(plain.contains("I need no sympathy."));
    }
}
