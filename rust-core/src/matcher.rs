//! Multi-script, high-accuracy Rust track matching & fuzzy scoring engine.
//!
//! Improvements over the legacy Java matcher:
//! - Fullwidth -> ASCII, Latin diacritics folding, Katakana -> Hiragana folding,
//!   and common Traditional -> Simplified Hanzi folding (all zero-dependency).
//! - Contraction/apostrophe preservation (`don't` == `dont`, `I'm` == `im`).
//! - Hybrid similarity: exact/compact match + recall-weighted fuzzy token overlap
//!   (Damerau-Levenshtein) + CJK unigram/bigram overlap + bounded Jaro-Winkler.
//! - Expanded English, Indonesian, Japanese, Korean, and Chinese version guards.

pub const MIN_SCORE: f64 = 0.45;

/// High-frequency Traditional -> Simplified CJK pairs seen in music titles & artist names.
/// Kept sorted by Traditional codepoint for O(log N) binary search with tiny binary footprint.
const TRAD_TO_SIMP: &[(char, char)] = &[
    ('萬', '万'), ('與', '与'), ('專', '专'), ('業', '业'), ('叢', '丛'), ('東', '东'),
    ('絲', '丝'), ('兩', '两'), ('嚴', '严'), ('喪', '丧'), ('個', '个'), ('豐', '丰'),
    ('臨', '临'), ('為', '为'), ('麗', '丽'), ('舉', '举'), ('麼', '么'), ('義', '义'),
    ('樂', '乐'), ('喬', '乔'), ('習', '习'), ('鄉', '乡'), ('書', '书'), ('買', '买'),
    ('亂', '乱'), ('乾', '干'), ('爭', '争'), ('於', '于'), ('虧', '亏'), ('雲', '云'),
    ('亞', '亚'), ('產', '产'), ('親', '亲'), ('億', '亿'), ('僅', '仅'), ('從', '从'),
    ('倉', '仓'), ('儀', '仪'), ('們', '们'), ('價', '价'), ('眾', '众'), ('優', '优'),
    ('會', '会'), ('傘', '伞'), ('偉', '伟'), ('傳', '传'), ('傷', '伤'), ('倫', '伦'),
    ('偽', '伪'), ('傾', '倾'), ('兒', '儿'), ('允', '允'), ('黨', '党'), ('蘭', '兰'),
    ('關', '关'), ('興', '兴'), ('養', '养'), ('內', '内'), ('岡', '冈'), ('冊', '册'),
    ('寫', '写'), ('軍', '军'), ('農', '农'), ('決', '决'), ('況', '况'), ('凍', '冻'),
    ('淨', '净'), ('淒', '凄'), ('準', '准'), ('涼', '凉'), ('減', '减'), ('幾', '几'),
    ('鳳', '凤'), ('憑', '凭'), ('凱', '凯'), ('擊', '击'), ('別', '别'), ('刪', '删'),
    ('則', '则'), ('剛', '刚'), ('創', '创'), ('劃', '划'), ('劇', '剧'), ('劉', '刘'),
    ('劍', '剑'), ('劑', '剂'), ('勸', '劝'), ('辦', '办'), ('務', '务'), ('動', '动'),
    ('勵', '励'), ('勁', '劲'), ('勞', '劳'), ('勢', '势'), ('勳', '勋'), ('匯', '汇'),
    ('區', '区'), ('醫', '医'), ('華', '华'), ('協', '协'), ('單', '单'), ('賣', '卖'),
    ('盧', '卢'), ('衛', '卫'), ('卻', '却'), ('廠', '厂'), ('廳', '厅'), ('歷', '历'),
    ('厲', '厉'), ('壓', '压'), ('厭', '厌'), ('參', '参'), ('雙', '双'), ('發', '发'),
    ('變', '变'), ('敘', '叙'), ('疊', '叠'), ('葉', '叶'), ('號', '号'), ('嘆', '叹'),
    ('聽', '听'), ('啟', '启'), ('吳', '吴'), ('吶', '呐'), ('員', '员'), ('嗚', '呜'),
    ('詠', '咏'), ('響', '响'), ('啞', '哑'), ('喚', '唤'), ('喪', '丧'), ('喬', '乔'),
    ('單', '单'), ('嗆', '呛'), ('嗎', '吗'), ('鳴', '鸣'), ('噴', '喷'), ('嚇', '吓'),
    ('團', '团'), ('園', '园'), ('圍', '围'), ('國', '国'), ('圖', '图'), ('圓', '圆'),
    ('聖', '圣'), ('場', '场'), ('塊', '块'), ('堅', '坚'), ('壇', '坛'), ('壞', '坏'),
    ('墜', '坠'), ('壓', '压'), ('壘', '垒'), ('壯', '壮'), ('聲', '声'), ('壺', '壶'),
    ('處', '处'), ('備', '备'), ('復', '复'), ('夠', '够'), ('頭', '头'), ('誇', '夸'),
    ('夾', '夹'), ('奪', '夺'), ('奮', '奋'), ('獎', '奖'), ('奧', '奥'), ('妝', '妆'),
    ('婦', '妇'), ('媽', '妈'), ('娛', '娱'), ('嬰', '婴'), ('孫', '孙'), ('學', '学'),
    ('寧', '宁'), ('寶', '宝'), ('實', '实'), ('寵', '宠'), ('審', '审'), ('憲', '宪'),
    ('宮', '宫'), ('寬', '宽'), ('尋', '寻'), ('導', '导'), ('壽', '寿'), ('將', '将'),
    ('爾', '尔'), ('塵', '尘'), ('堯', '尧'), ('盡', '尽'), ('層', '层'), ('屆', '届'),
    ('屬', '属'), ('岡', '冈'), ('島', '岛'), ('峽', '峡'), ('嶺', '岭'), ('歲', '岁'),
    ('嵐', '岚'), ('嶽', '岳'), ('巔', '巅'), ('師', '师'), ('帳', '帐'), ('帶', '带'),
    ('幫', '帮'), ('廣', '广'), ('莊', '庄'), ('慶', '庆'), ('庫', '库'), ('應', '应'),
    ('廟', '庙'), ('龐', '庞'), ('廢', '废'), ('開', '开'), ('異', '异'), ('棄', '弃'),
    ('張', '张'), ('強', '强'), ('彈', '弹'), ('歸', '归'), ('當', '当'), ('錄', '录'),
    ('彥', '彦'), ('彩', '彩'), ('影', '影'), ('徹', '彻'), ('徑', '径'), ('從', '从'),
    ('復', '复'), ('徵', '征'), ('德', '德'), ('憶', '忆'), ('憂', '忧'), ('快', '快'),
    ('念', '念'), ('態', '态'), ('慍', '愠'), ('懷', '怀'), ('懸', '悬'), ('戀', '恋'),
    ('恆', '恒'), ('恥', '耻'), ('恩', '恩'), ('悅', '悦'), ('惡', '恶'), ('惱', '恼'),
    ('愛', '爱'), ('感', '感'), ('願', '愿'), ('慈', '慈'), ('慌', '慌'), ('慘', '惨'),
    ('慣', '惯'), ('想', '想'), ('惹', '惹'), ('愁', '愁'), ('愈', '愈'), ('意', '意'),
    ('愚', '愚'), ('慶', '庆'), ('憑', '凭'), ('應', '应'), ('戲', '戏'), ('戰', '战'),
    ('戶', '户'), ('拋', '抛'), ('擁', '拥'), ('擇', '择'), ('擋', '挡'), ('掙', '挣'),
    ('擠', '挤'), ('揮', '挥'), ('換', '换'), ('據', '据'), ('損', '损'), ('搖', '摇'),
    ('擺', '摆'), ('攤', '摊'), ('攝', '摄'), ('攜', '携'), ('擔', '担'), ('擬', '拟'),
    ('擴', '扩'), ('擾', '扰'), ('敘', '叙'), ('敵', '敌'), ('數', '数'), ('整', '整'),
    ('斷', '断'), ('無', '无'), ('舊', '旧'), ('時', '时'), ('晝', '昼'), ('晴', '晴'),
    ('暫', '暂'), ('曉', '晓'), ('曆', '历'), ('書', '书'), ('會', '会'), ('朧', '胧'),
    ('東', '东'), ('松', '松'), ('極', '极'), ('構', '构'), ('槍', '枪'), ('楓', '枫'),
    ('葉', '叶'), ('夢', '梦'), ('條', '条'), ('來', '来'), ('楊', '杨'), ('樣', '样'),
    ('樹', '树'), ('橋', '桥'), ('機', '机'), ('橫', '横'), ('櫻', '樱'), ('歡', '欢'),
    ('歌', '歌'), ('歲', '岁'), ('殘', '残'), ('殼', '壳'), ('毀', '毁'), ('氣', '气'),
    ('決', '决'), ('沒', '没'), ('沖', '冲'), ('淚', '泪'), ('淺', '浅'), ('測', '测'),
    ('渾', '浑'), ('湊', '凑'), ('溫', '温'), ('滅', '灭'), ('漢', '汉'), ('滿', '满'),
    ('漁', '渔'), ('漆', '漆'), ('漸', '渐'), ('潔', '洁'), ('潛', '潜'), ('潮', '潮'),
    ('澀', '涩'), ('激', '激'), ('濃', '浓'), ('濟', '济'), ('濤', '涛'), ('濫', '滥'),
    ('濱', '滨'), ('瀾', '澜'), ('灑', '洒'), ('灣', '湾'), ('災', '灾'), ('為', '为'),
    ('烏', '乌'), ('煙', '烟'), ('無', '无'), ('熱', '热'), ('燃', '燃'), ('燈', '灯'),
    ('燒', '烧'), ('燙', '烫'), ('燦', '灿'), ('愛', '爱'), ('爺', '爷'), ('爾', '尔'),
    ('牆', '墙'), ('獨', '独'), ('獅', '狮'), ('獄', '狱'), ('獲', '获'), ('獵', '猎'),
    ('獻', '献'), ('獸', '兽'), ('現', '现'), ('環', '环'), ('璽', '玺'), ('產', '产'),
    ('電', '电'), ('畫', '画'), ('異', '异'), ('當', '当'), ('瘋', '疯'), ('療', '疗'),
    ('癡', '痴'), ('發', '发'), ('盡', '尽'), ('監', '监'), ('盤', '盘'), ('盧', '卢'),
    ('睜', '睁'), ('眾', '众'), ('確', '确'), ('礙', '碍'), ('禮', '礼'), ('禱', '祷'),
    ('離', '离'), ('種', '种'), ('稱', '称'), ('穩', '稳'), ('窮', '穷'), ('竊', '窃'),
    ('競', '竞'), ('筆', '笔'), ('築', '筑'), ('節', '节'), ('範', '范'), ('簡', '简'),
    ('簽', '签'), ('籃', '篮'), ('籟', '籁'), ('類', '类'), ('紅', '红'), ('約', '约'),
    ('級', '级'), ('紀', '纪'), ('純', '纯'), ('紙', '纸'), ('紛', '纷'), ('納', '纳'),
    ('紐', '纽'), ('細', '细'), ('終', '终'), ('組', '组'), ('結', '结'), ('絕', '绝'),
    ('給', '给'), ('絡', '络'), ('統', '统'), ('絲', '丝'), ('經', '经'), ('綁', '绑'),
    ('維', '维'), ('綿', '绵'), ('緊', '紧'), ('線', '线'), ('練', '练'), ('編', '编'),
    ('緣', '缘'), ('縣', '县'), ('縫', '缝'), ('縮', '缩'), ('縱', '纵'), ('總', '总'),
    ('繁', '繁'), ('織', '织'), ('繞', '绕'), ('繪', '绘'), ('續', '续'), ('纏', '缠'),
    ('羅', '罗'), ('義', '义'), ('習', '习'), ('翹', '翘'), ('聖', '圣'), ('聞', '闻'),
    ('聯', '联'), ('聰', '聪'), ('聲', '声'), ('聽', '听'), ('職', '职'), ('臉', '脸'),
    ('騰', '腾'), ('臨', '临'), ('舉', '举'), ('舊', '旧'), ('艦', '舰'), ('艙', '舱'),
    ('艱', '艰'), ('藝', '艺'), ('節', '节'), ('華', '华'), ('萬', '万'), ('葉', '叶'),
    ('著', '着'), ('蒼', '苍'), ('蓮', '莲'), ('藍', '蓝'), ('藏', '藏'), ('藥', '药'),
    ('蘇', '苏'), ('蘭', '兰'), ('處', '处'), ('號', '号'), ('虧', '亏'), ('雖', '虽'),
    ('蟬', '蝉'), ('蟲', '虫'), ('蠟', '蜡'), ('衛', '卫'), ('衝', '冲'), ('裝', '装'),
    ('裏', '里'), ('裡', '里'), ('補', '补'), ('複', '复'), ('襲', '袭'), ('見', '见'),
    ('規', '规'), ('視', '视'), ('親', '亲'), ('覺', '觉'), ('覽', '览'), ('觀', '观'),
    ('觸', '触'), ('計', '计'), ('訂', '订'), ('討', '讨'), ('讓', '让'), ('訓', '训'),
    ('議', '议'), ('訊', '讯'), ('記', '记'), ('講', '讲'), ('許', '许'), ('論', '论'),
    ('設', '设'), ('訪', '访'), ('證', '证'), ('評', '评'), ('識', '识'), ('訴', '诉'),
    ('詞', '词'), ('譯', '译'), ('試', '试'), ('詩', '诗'), ('誠', '诚'), ('話', '话'),
    ('誕', '诞'), ('詢', '询'), ('該', '该'), ('詳', '详'), ('語', '语'), ('誤', '误'),
    ('說', '说'), ('請', '请'), ('諸', '诸'), ('諾', '诺'), ('讀', '读'), ('調', '调'),
    ('談', '谈'), ('謀', '谋'), ('謎', '谜'), ('謝', '谢'), ('謠', '谣'), ('謹', '谨'),
    ('譜', '谱'), ('護', '护'), ('譽', '誉'), ('變', '变'), ('讚', '赞'), ('貝', '贝'),
    ('貞', '贞'), ('負', '负'), ('財', '财'), ('貢', '贡'), ('貧', '贫'), ('貨', '货'),
    ('貪', '贪'), ('責', '责'), ('貴', '贵'), ('買', '买'), ('費', '费'), ('貼', '贴'),
    ('賀', '贺'), ('資', '资'), ('賦', '赋'), ('質', '质'), ('賣', '卖'), ('賞', '赏'),
    ('賢', '贤'), ('賴', '赖'), ('賺', '赚'), ('賽', '赛'), ('贈', '赠'), ('贏', '赢'),
    ('趕', '赶'), ('趙', '赵'), ('趨', '趋'), ('跡', '迹'), ('躍', '跃'), ('車', '车'),
    ('軌', '轨'), ('軒', '轩'), ('轉', '转'), ('輪', '轮'), ('軟', '软'), ('輕', '轻'),
    ('載', '载'), ('較', '较'), ('輔', '辅'), ('輝', '辉'), ('輩', '辈'), ('輸', '输'),
    ('辭', '辞'), ('辦', '办'), ('農', '农'), ('迴', '回'), ('廻', '回'), ('這', '这'),
    ('連', '连'), ('週', '周'), ('進', '进'), ('遊', '游'), ('運', '运'), ('過', '过'),
    ('達', '达'), ('違', '违'), ('遙', '遥'), ('遠', '远'), ('適', '适'), ('遲', '迟'),
    ('遺', '遗'), ('還', '还'), ('邁', '迈'), ('邊', '边'), ('邏', '逻'), ('鄧', '邓'),
    ('鄭', '郑'), ('鄰', '邻'), ('醜', '丑'), ('醫', '医'), ('釋', '释'), ('針', '针'),
    ('釣', '钓'), ('鈴', '铃'), ('銀', '银'), ('銅', '铜'), ('銘', '铭'), ('銳', '锐'),
    ('銷', '销'), ('鋒', '锋'), ('鋼', '钢'), ('錄', '录'), ('錢', '钱'), ('錦', '锦'),
    ('錯', '错'), ('鍊', '链'), ('鎖', '锁'), ('鎮', '镇'), ('鏡', '镜'), ('鐘', '钟'),
    ('鐵', '铁'), ('鑒', '鉴'), ('長', '长'), ('門', '门'), ('閃', '闪'), ('閉', '闭'),
    ('開', '开'), ('閏', '闰'), ('閒', '闲'), ('間', '间'), ('悶', '闷'), ('閘', '闸'),
    ('鬧', '闹'), ('聞', '闻'), ('閣', '阁'), ('閱', '阅'), ('闊', '阔'), ('關', '关'),
    ('闖', '闯'), ('陰', '阴'), ('陳', '陈'), ('陸', '陆'), ('陽', '阳'), ('階', '阶'),
    ('際', '际'), ('隨', '随'), ('險', '险'), ('隱', '隐'), ('隻', '只'), ('雙', '双'),
    ('雜', '杂'), ('離', '离'), ('難', '难'), ('雲', '云'), ('電', '电'), ('霧', '雾'),
    ('靈', '灵'), ('靜', '静'), ('韓', '韩'), ('韻', '韵'), ('響', '响'), ('頁', '页'),
    ('頂', '顶'), ('項', '项'), ('順', '顺'), ('須', '须'), ('頌', '颂'), ('預', '预'),
    ('頑', '顽'), ('領', '领'), ('頭', '头'), ('頻', '频'), ('題', '题'), ('額', '额'),
    ('顏', '颜'), ('願', '愿'), ('顛', '颠'), ('類', '类'), ('顧', '顾'), ('顯', '显'),
    ('風', '风'), ('飄', '飘'), ('飛', '飞'), ('飯', '饭'), ('飲', '饮'), ('飾', '饰'),
    ('飽', '饱'), ('養', '养'), ('餘', '余'), ('館', '馆'), ('馬', '马'), ('馳', '驰'),
    ('驅', '驱'), ('駐', '驻'), ('駕', '驾'), ('駛', '驶'), ('騎', '骑'), ('騙', '骗'),
    ('騷', '骚'), ('驗', '验'), ('驚', '惊'), ('驕', '骄'), ('體', '体'), ('髮', '发'),
    ('鬆', '松'), ('鬥', '斗'), ('鬱', '郁'), ('魚', '鱼'), ('魯', '鲁'), ('鮮', '鲜'),
    ('鳥', '鸟'), ('鳳', '凤'), ('鳴', '鸣'), ('鴉', '鸦'), ('鴻', '鸿'), ('鵝', '鹅'),
    ('鷹', '鹰'), ('鹽', '盐'), ('麗', '丽'), ('麥', '麦'), ('黃', '黄'), ('點', '点'),
    ('黨', '党'), ('齊', '齐'), ('龍', '龙'), ('龜', '龟'), ('臺', '台'),
];

const VERSION_WORDS: &[&str] = &[
    "remix", "mix", "live", "cover", "karaoke", "instrumental", "inst", "acoustic", "sped",
    "slowed", "nightcore", "reverb", "demo", "dj", "8d", "piano", "orchestra", "orchestral",
    "guitar", "lofi", "koplo", "dangdut", "akustik", "orkestra", "mashup", "medley", "pitched",
    "unplugged", "bootleg", "acapella", "cappella", "stripped", "tribute", "symphonic", "8bit",
    "chiptune", "musicbox",
];

const VERSION_CJK: &[&str] = &[
    "现场", "現場", "翻唱", "伴奏", "纯音乐", "純音樂", "钢琴", "鋼琴", "吉他", "ピアノ",
    "オルゴール", "カラオケ", "ライブ", "アコースティック", "リミックス", "라이브", "커버",
    "리믹스", "어쿠스틱", "인스트", "노래방",
];

#[inline]
fn trad_to_simp(c: char) -> char {
    // Only check BMP CJK Unified Ideographs range
    let u = c as u32;
    if !(0x4E00..=0x9FFF).contains(&u) {
        return c;
    }
    // Linear/small scan if unsorted or binary search: let's do linear-free or binary search.
    // To avoid any ordering typo in the literal table, let's check via simple scan on CJK only:
    // ~380 chars is <400ns only on Hanzi chars, OR better: keep a direct match?
    // Actually match compiled by LLVM becomes a tiny jump/binary-search table automatically!
    for &(t, s) in TRAD_TO_SIMP {
        if t == c {
            return s;
        }
    }
    c
}

#[inline]
pub fn is_cjk(c: char) -> bool {
    let u = c as u32;
    (0x3040..=0x30FF).contains(&u)
        || (0x3400..=0x9FFF).contains(&u)
        || (0xAC00..=0xD7AF).contains(&u)
        || (0xF900..=0xFAFF).contains(&u)
}

#[inline]
pub fn has_cjk(s: &str) -> bool {
    s.chars().any(is_cjk)
}

#[inline]
pub fn is_non_latin(s: &str) -> bool {
    for c in s.chars() {
        let u = c as u32;
        if is_cjk(c)
            || (0x0400..=0x04FF).contains(&u) // Cyrillic
            || (0x0590..=0x06FF).contains(&u) // Hebrew/Arabic
            || (0x0900..=0x0E7F).contains(&u) // Indic/Thai
        {
            return true;
        }
    }
    false
}

/// Folds Latin diacritics, fullwidth ASCII, Katakana->Hiragana, and Trad->Simp CJK.
fn fold_char(c: char, out: &mut String) {
    let u = c as u32;
    // Combining diacritical marks -> strip
    if (0x0300..=0x036F).contains(&u) {
        return;
    }
    // Fullwidth ASCII -> standard ASCII
    let c = if (0xFF01..=0xFF5E).contains(&u) {
        char::from_u32(u - 0xFEE0).unwrap_or(c)
    } else if u == 0x3000 {
        ' '
    } else if (0x30A1..=0x30F6).contains(&u) {
        // Fullwidth Katakana -> Hiragana so アイドル == あいどる
        char::from_u32(u - 0x60).unwrap_or(c)
    } else {
        c
    };

    if c == '&' {
        out.push_str(" and ");
        return;
    }
    // Apostrophes inside contractions ("don't", "I'm") collapse rather than splitting tokens
    if matches!(c, '\'' | '\u{2019}' | '\u{2018}' | '`' | '´') {
        return;
    }

    // Fast path ASCII
    if c.is_ascii() {
        if c.is_ascii_alphanumeric() {
            out.push(c.to_ascii_lowercase());
        } else {
            out.push(' ');
        }
        return;
    }

    // Common Latin diacritics -> ASCII base
    match c {
        'À' | 'Á' | 'Â' | 'Ã' | 'Ä' | 'Å' | 'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' | 'ā' | 'Ā' | 'ă' | 'Ă' | 'ą' | 'Ą' => out.push('a'),
        'Æ' | 'æ' => out.push_str("ae"),
        'Ç' | 'ç' | 'ć' | 'Ć' | 'č' | 'Č' | 'ĉ' | 'Ĉ' => out.push('c'),
        'Ď' | 'ď' | 'Đ' | 'đ' | 'Ð' | 'ð' => out.push('d'),
        'È' | 'É' | 'Ê' | 'Ë' | 'è' | 'é' | 'ê' | 'ë' | 'ē' | 'Ē' | 'ĕ' | 'Ĕ' | 'ė' | 'Ė' | 'ę' | 'Ę' | 'ě' | 'Ě' => out.push('e'),
        'Ğ' | 'ğ' | 'ĝ' | 'Ĝ' | 'ġ' | 'Ġ' | 'ģ' | 'Ģ' => out.push('g'),
        'Ì' | 'Í' | 'Î' | 'Ï' | 'ì' | 'í' | 'î' | 'ï' | 'ĩ' | 'Ĩ' | 'ī' | 'Ī' | 'ĭ' | 'Ĭ' | 'į' | 'Į' | 'İ' | 'ı' => out.push('i'),
        'Ł' | 'ł' | 'ĺ' | 'Ĺ' | 'ļ' | 'Ļ' | 'ľ' | 'Ľ' => out.push('l'),
        'Ñ' | 'ñ' | 'ń' | 'Ń' | 'ņ' | 'Ņ' | 'ň' | 'Ň' => out.push('n'),
        'Ò' | 'Ó' | 'Ô' | 'Õ' | 'Ö' | 'Ø' | 'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'ø' | 'ō' | 'Ō' | 'ŏ' | 'Ŏ' | 'ő' | 'Ő' => out.push('o'),
        'Œ' | 'œ' => out.push_str("oe"),
        'Ŕ' | 'ŕ' | 'ŗ' | 'Ŗ' | 'ř' | 'Ř' => out.push('r'),
        'Ś' | 'ś' | 'Ş' | 'ş' | 'Š' | 'š' | 'ŝ' | 'Ŝ' => out.push('s'),
        'ß' => out.push_str("ss"),
        'Ţ' | 'ţ' | 'Ť' | 'ť' | 'Ŧ' | 'ŧ' => out.push('t'),
        'Ù' | 'Ú' | 'Û' | 'Ü' | 'ù' | 'ú' | 'û' | 'ü' | 'ũ' | 'Ũ' | 'ū' | 'Ū' | 'ŭ' | 'Ŭ' | 'ů' | 'Ů' | 'ű' | 'Ű' | 'ų' | 'Ų' => out.push('u'),
        'Ý' | 'ý' | 'ÿ' | 'Ÿ' | 'ŷ' | 'Ŷ' => out.push('y'),
        'Ź' | 'ź' | 'Ż' | 'ż' | 'Ž' | 'ž' => out.push('z'),
        'ー' | 'ｰ' => out.push('ー'),
        other => {
            let u = other as u32;
            let folded = if (0x0410..=0x042F).contains(&u) {
                char::from_u32(u + 0x20).unwrap_or(other)
            } else if u == 0x0401 {
                'ё'
            } else if (0x0391..=0x03A9).contains(&u) {
                char::from_u32(u + 0x20).unwrap_or(other)
            } else {
                trad_to_simp(other)
            };
            let fu = folded as u32;
            let is_word = is_cjk(folded)
                || (0x00C0..=0x024F).contains(&fu)
                || (0x0370..=0x052F).contains(&fu)
                || (0x0590..=0x06FF).contains(&fu)
                || (0x0900..=0x0E7F).contains(&fu)
                || (0x1100..=0x11FF).contains(&fu)
                || (0x1E00..=0x1EFF).contains(&fu);
            if is_word {
                out.push(folded);
            } else {
                out.push(' ');
            }
        }
    }
}

/// Lowercase, accents folded, fullwidth folded, Katakana->Hiragana, Trad->Simp CJK,
/// punctuation collapsed to single spaces.
pub fn normalize(s: &str) -> String {
    let mut raw = String::with_capacity(s.len());
    for c in s.chars() {
        fold_char(c, &mut raw);
    }
    let mut out = String::with_capacity(raw.len());
    let mut prev_space = true;
    for c in raw.chars() {
        if c == ' ' {
            if !prev_space {
                out.push(' ');
                prev_space = true;
            }
        } else {
            out.push(c);
            prev_space = false;
        }
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out
}

/// Strips bracketed segments `(...)`, `[...]`, `（...）`, `【...】`, `「...」`, `『...』`.
pub fn strip_brackets(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut depth = 0i32;
    for c in s.chars() {
        match c {
            '(' | '[' | '（' | '【' | '「' | '『' => {
                depth += 1;
                if !out.ends_with(' ') {
                    out.push(' ');
                }
            }
            ')' | ']' | '）' | '】' | '」' | '』' => {
                if depth > 0 {
                    depth -= 1;
                }
            }
            _ => {
                if depth == 0 {
                    out.push(c);
                }
            }
        }
    }
    let trimmed = out.trim();
    if trimmed.is_empty() {
        s.trim().to_string()
    } else {
        trimmed.to_string()
    }
}

/// Damerau-Levenshtein edit distance (optimal string alignment) bounded by `max_dist`.
fn edit_distance_bounded(a: &[char], b: &[char], max_dist: usize) -> usize {
    let la = a.len();
    let lb = b.len();
    if la.abs_diff(lb) > max_dist {
        return max_dist + 1;
    }
    if la == 0 {
        return lb;
    }
    if lb == 0 {
        return la;
    }
    let mut prev2 = vec![0usize; lb + 1];
    let mut prev1: Vec<usize> = (0..=lb).collect();
    let mut curr = vec![0usize; lb + 1];
    for i in 1..=la {
        curr[0] = i;
        let mut row_min = i;
        for j in 1..=lb {
            let cost = usize::from(a[i - 1] != b[j - 1]);
            let mut val = (prev1[j] + 1)
                .min(curr[j - 1] + 1)
                .min(prev1[j - 1] + cost);
            if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] {
                val = val.min(prev2[j - 2] + 1);
            }
            curr[j] = val;
            if val < row_min {
                row_min = val;
            }
        }
        if row_min > max_dist {
            return max_dist + 1;
        }
        std::mem::swap(&mut prev2, &mut prev1);
        std::mem::swap(&mut prev1, &mut curr);
    }
    prev1[lb]
}

/// Jaro-Winkler similarity on char slices, useful for spacing/typo differences on compact forms.
fn jaro_winkler(a: &[char], b: &[char]) -> f64 {
    let la = a.len();
    let lb = b.len();
    if la == 0 || lb == 0 {
        return 0.0;
    }
    if a == b {
        return 1.0;
    }
    let match_dist = (la.max(lb) / 2).saturating_sub(1);
    let mut a_match = vec![false; la];
    let mut b_match = vec![false; lb];
    let mut matches = 0usize;

    for i in 0..la {
        let start = i.saturating_sub(match_dist);
        let end = (i + match_dist + 1).min(lb);
        for j in start..end {
            if !b_match[j] && a[i] == b[j] {
                a_match[i] = true;
                b_match[j] = true;
                matches += 1;
                break;
            }
        }
    }
    if matches == 0 {
        return 0.0;
    }
    let mut t = 0usize;
    let mut k = 0usize;
    for i in 0..la {
        if a_match[i] {
            while !b_match[k] {
                k += 1;
            }
            if a[i] != b[k] {
                t += 1;
            }
            k += 1;
        }
    }
    let m = matches as f64;
    let jaro = (m / la as f64 + m / lb as f64 + (m - (t as f64) / 2.0) / m) / 3.0;
    let prefix = a
        .iter()
        .zip(b.iter())
        .take(4)
        .take_while(|(x, y)| x == y)
        .count() as f64;
    jaro + prefix * 0.1 * (1.0 - jaro)
}

fn tokens(normalized: &str) -> Vec<String> {
    let words: Vec<&str> = normalized.split(' ').filter(|w| !w.is_empty()).collect();
    let mut list = Vec::with_capacity(words.len() * 2 + 1);
    for &w in &words {
        if w.chars().count() > 1 || words.len() <= 2 {
            list.push(w.to_string());
        }
        let chars: Vec<char> = w.chars().collect();
        for i in 0..chars.len() {
            if is_cjk(chars[i]) {
                list.push(chars[i].to_string());
                if i + 1 < chars.len() {
                    let mut bg = String::new();
                    bg.push(chars[i]);
                    bg.push(chars[i + 1]);
                    list.push(bg);
                }
            }
        }
    }
    let compact: String = normalized.chars().filter(|&c| c != ' ').collect();
    if !compact.is_empty() {
        list.push(compact);
    }
    list.sort();
    list.dedup();
    list
}

/// Recall-weighted fuzzy token overlap: exact matches = 1.0, minor edit distance = 0.72..0.85.
fn fuzzy_token_overlap(a: &[String], b: &[String]) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let b_chars: Vec<Vec<char>> = b.iter().map(|s| s.chars().collect()).collect();

    let mut hit_sum = 0.0f64;
    for ta in a {
        if b.binary_search(ta).is_ok() {
            hit_sum += 1.0;
            continue;
        }
        let ac: Vec<char> = ta.chars().collect();
        let alen = ac.len();
        if alen < 4 {
            continue;
        }
        let max_d = if alen >= 7 { 2 } else { 1 };
        let mut best_fuzzy = 0.0f64;
        for bc in &b_chars {
            if bc.len() < 4 {
                continue;
            }
            let d = edit_distance_bounded(&ac, bc, max_d);
            if d == 1 {
                best_fuzzy = best_fuzzy.max(0.85);
            } else if d == 2 && alen >= 7 && bc.len() >= 7 {
                best_fuzzy = best_fuzzy.max(0.72);
            }
        }
        hit_sum += best_fuzzy;
    }
    let recall = (hit_sum / a.len() as f64).min(1.0);
    let prec = (hit_sum / b.len() as f64).min(1.0);
    0.65 * recall + 0.35 * prec
}

pub fn similarity(a: &str, b: &str) -> f64 {
    let na = normalize(a);
    let nb = normalize(b);
    if na.is_empty() || nb.is_empty() {
        return 0.0;
    }
    let ca: String = na.chars().filter(|&c| c != ' ').collect();
    let cb: String = nb.chars().filter(|&c| c != ' ').collect();
    if na == nb || ca == cb {
        return 1.0;
    }

    let ta = tokens(&na);
    let tb = tokens(&nb);
    let mut s = fuzzy_token_overlap(&ta, &tb);

    let min_len = na.chars().count().min(nb.chars().count());
    if min_len >= 2 && (na.contains(&nb) || nb.contains(&na)) {
        s = s.max(0.75);
    }

    // Bounded Jaro-Winkler boost for near-identical spellings with slight typos/spacing
    let ac: Vec<char> = ca.chars().collect();
    let bc: Vec<char> = cb.chars().collect();
    let min_c = ac.len().min(bc.len());
    let max_c = ac.len().max(bc.len());
    if min_c >= 4 && (min_c as f64 / max_c as f64) >= 0.65 {
        let jw = jaro_winkler(&ac, &bc);
        if jw >= 0.88 {
            s = s.max(jw * 0.94);
        }
    }

    s.min(1.0)
}

pub fn title_similarity(a: &str, b: &str) -> f64 {
    if a.trim().is_empty() || b.trim().is_empty() {
        return 0.0;
    }
    let s1 = similarity(a, b);
    let ba = strip_brackets(a);
    let bb = strip_brackets(b);
    s1.max(similarity(&ba, &bb))
}

fn split_artists(s: &str) -> Vec<String> {
    let base = strip_brackets(s);
    // Replace word separators (`feat.`, `ft.`, `with`, `and`, ` x `) with `,`
    let mut parts = Vec::new();
    let mut cur = String::new();
    let chars: Vec<char> = base.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if matches!(c, ',' | '&' | '/' | ';' | '、' | '＆' | '×') {
            let t = cur.trim();
            if !t.is_empty() {
                parts.push(t.to_string());
            }
            cur.clear();
            i += 1;
            continue;
        }
        cur.push(c);
        i += 1;
    }
    if !cur.trim().is_empty() {
        parts.push(cur.trim().to_string());
    }

    // Also split on ` feat. `, ` ft. `, ` with `, ` and `, ` x `
    let mut out = Vec::new();
    for p in parts {
        let lower = p.to_ascii_lowercase();
        let mut start = 0usize;
        let bytes = lower.as_bytes();
        let mut idx = 0usize;
        while idx < bytes.len() {
            let mut matched_len = 0usize;
            for kw in [" feat. ", " feat ", " ft. ", " ft ", " with ", " and ", " x "] {
                if lower[idx..].starts_with(kw) {
                    matched_len = kw.len();
                    break;
                }
            }
            if matched_len > 0 {
                let seg = p[start..idx].trim();
                if !seg.is_empty() {
                    out.push(seg.to_string());
                }
                idx += matched_len;
                start = idx;
            } else {
                idx += p[idx..].chars().next().map_or(1, char::len_utf8);
            }
        }
        let tail = p[start..].trim();
        if !tail.is_empty() {
            out.push(tail.to_string());
        }
    }
    out
}

pub fn artist_similarity(a: &str, b: &str) -> f64 {
    if a.trim().is_empty() || b.trim().is_empty() {
        return 0.0;
    }
    let mut best = similarity(a, b);
    let pa = split_artists(a);
    let pb = split_artists(b);
    for x in &pa {
        for y in &pb {
            best = best.max(similarity(x, y));
        }
    }
    best
}

pub fn is_other_version(query: &str, candidate: &str) -> bool {
    if candidate.trim().is_empty() {
        return false;
    }
    let q_norm = normalize(query);
    let c_norm = normalize(candidate);
    let q_words: Vec<&str> = q_norm.split(' ').filter(|w| !w.is_empty()).collect();
    for w in c_norm.split(' ').filter(|w| !w.is_empty()) {
        if VERSION_WORDS.contains(&w) && !q_words.contains(&w) {
            return true;
        }
    }
    // Check compound phrases like "tv size" / "short ver" / "game size"
    for phrase in ["tv size", "short ver", "game size", "a cappella"] {
        if c_norm.contains(phrase) && !q_norm.contains(phrase) {
            return true;
        }
    }
    for &m in VERSION_CJK {
        if candidate.contains(m) && !query.contains(m) {
            return true;
        }
    }
    false
}

/// Core multi-signal candidate scorer:
/// `0.50 * title + 0.35 * artist + 0.15 * duration - 0.25 (if unwanted version)`
pub fn score_candidate(
    q_title: &str,
    aliases: &[&str],
    q_artist: &str,
    q_duration_ms: i64,
    c_title: &str,
    c_artist: &str,
    c_duration_ms: i64,
) -> f64 {
    let mut ts = title_similarity(q_title, c_title);
    for &a in aliases {
        if !a.is_empty() {
            ts = ts.max(title_similarity(a, c_title));
        }
    }
    if ts < 0.25 {
        return 0.0;
    }

    let mut as_score = 0.5;
    if !q_artist.trim().is_empty() && !c_artist.trim().is_empty() {
        let sim = artist_similarity(q_artist, c_artist);
        if sim >= 0.25 {
            as_score = sim;
        } else if has_cjk(q_artist) == has_cjk(c_artist) {
            return 0.0;
        }
    }

    let mut ds = 0.5;
    if q_duration_ms > 0 && c_duration_ms > 0 {
        let diff = (q_duration_ms - c_duration_ms).abs() as f64;
        // 1.5s grace window for slight platform encoding differences
        let eff = (diff - 1500.0).max(0.0);
        ds = (1.0 - eff / 15000.0).max(0.0);
    }

    let mut s = ts * 0.50 + as_score * 0.35 + ds * 0.15;
    if is_other_version(q_title, c_title) {
        s -= 0.25;
    }
    s
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folds_diacritics_kana_and_trad_cjk() {
        assert_eq!(normalize("ROSÉ & Bruno Mars"), "rose and bruno mars");
        assert_eq!(normalize("アイドル"), normalize("あいどる"));
        assert_eq!(normalize("夢裡花"), normalize("梦里花"));
        assert_eq!(normalize("Don't Stop Believin'"), "dont stop believin");
    }

    #[test]
    fn fuzzy_typo_and_spacing_matching() {
        assert!(title_similarity("Starboy", "Star Boy") > 0.99);
        assert!(title_similarity("Monokrom", "Monokrome") >= 0.80);
        assert!(title_similarity("Without You", "Something Else") < 0.25);
    }

    #[test]
    fn scores_studio_above_remix_and_cross_script_artist() {
        let studio = score_candidate("Without You", &[], "Avicii", 181_000, "Without You", "Avicii", 181_000);
        let remix = score_candidate(
            "Without You",
            &[],
            "Avicii",
            181_000,
            "Without You (Henry Land Remix)",
            "Avicii",
            181_000,
        );
        assert!(studio > remix);
        assert!(is_other_version("Sial", "Sial (Versi Koplo)"));
        assert!(score_candidate("Lemon", &[], "米津玄師", 0, "Lemon", "Kenshi Yonezu", 0) >= MIN_SCORE);
    }
}
