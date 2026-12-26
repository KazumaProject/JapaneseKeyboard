#include "zero_query_category.h"

#include <algorithm>
#include <cstdint>
#include <iterator>

namespace zero_query {
namespace {

using Text = std::u16string_view;

// IDs are shared with the IME. Keep a parent distinct from an unknown child.
enum Category : int {
    Unknown = 0,
    Person = 100, Name = 101, Titled = 102,
    Place = 200, Region = 201, Terminal = 202, School = 203, Medical = 204, Shop = 205,
    Organization = 300, Company = 301,
    Transport = 400, Vehicle = 401,
    FoodDrink = 500, Food = 501, Drink = 502,
    Work = 600, Video = 601, Book = 602, Music = 603, Game = 604,
    Time = 700, Date = 701, Clock = 702, Duration = 703,
    Quantity = 800, Money = 801, Count = 802,
    Goods = 900, Product = 901,
    Action = 1000, Activity = 1001, Request = 1002,
};

enum Particle { Bare, Wa, Ga, Wo, Ni, De, To, No, He, Mo, Kara, Made, NiWa, DeWa };
constexpr Text kParticles[] = {
    u"", u"は", u"が", u"を", u"に", u"で", u"と", u"の",
    u"へ", u"も", u"から", u"まで", u"には", u"では",
};

constexpr bool ends(Text text, Text suffix) {
    return text.size() >= suffix.size() && text.substr(text.size() - suffix.size()) == suffix;
}

constexpr Particle endingParticle(Text text) {
    // Longest first: in particular, には and では must not become は.
    for (int i = DeWa; i > Bare; --i) {
        if (ends(text, kParticles[i])) return static_cast<Particle>(i);
    }
    return Bare;
}

// Surface-only entries. Limit productive matching to the separate, explicit
// noun markers below: e.g. バス停 is not a vehicle, and 音楽室 is not music.
struct WordGroup {
    Category category;
    std::array<Text, 10> words;
};
constexpr WordGroup kWords[] = {
    {Region, {u"地域", u"地元", u"海外", u"国内", u"外国", u"故郷", u"実家", u"自宅"}},
    {Terminal, {u"駅", u"空港", u"港", u"バス停", u"停留所", u"乗り場", u"ターミナル"}},
    {School, {u"学校", u"高校", u"大学", u"大学院", u"幼稚園", u"保育園", u"中学", u"小学校", u"中学校"}},
    {Medical, {u"病院", u"医院", u"クリニック", u"診療所", u"歯医者", u"歯科", u"内科", u"眼科"}},
    {Shop, {u"店", u"お店", u"店舗", u"スーパー", u"コンビニ", u"百貨店", u"デパート", u"書店", u"本屋", u"薬局"}},
    {Shop, {u"レストラン", u"カフェ", u"喫茶店", u"居酒屋", u"飲食店", u"食堂", u"パン屋", u"ドラッグストア"}},
    {Company, {u"会社", u"企業", u"団体", u"法人", u"組織", u"協会", u"組合", u"財団", u"委員会"}},
    {Vehicle, {u"電車", u"列車", u"新幹線", u"地下鉄", u"路面電車", u"モノレール", u"特急", u"特急列車", u"汽車"}},
    {Vehicle, {u"バス", u"高速バス", u"路線バス", u"夜行バス", u"観光バス", u"シャトルバス", u"タクシー", u"車", u"自動車"}},
    {Vehicle, {u"自転車", u"バイク", u"オートバイ", u"レンタカー", u"飛行機", u"ヘリコプター", u"船", u"フェリー", u"ボート"}},
    {Food, {u"ご飯", u"ごはん", u"御飯", u"朝食", u"昼食", u"夕食", u"朝ご飯", u"昼ご飯", u"晩ご飯", u"晩御飯"}},
    {Food, {u"朝ごはん", u"昼ごはん", u"晩ごはん", u"ランチ", u"ディナー", u"弁当", u"お弁当", u"おにぎり", u"パン", u"サンドイッチ"}},
    {Food, {u"ラーメン", u"うどん", u"蕎麦", u"パスタ", u"ピザ", u"カレー", u"カレーライス", u"寿司", u"お寿司", u"焼肉"}},
    {Food, {u"サラダ", u"野菜", u"果物", u"フルーツ", u"ケーキ", u"お菓子", u"デザート", u"アイスクリーム", u"チョコレート"}},
    {Drink, {u"お茶", u"緑茶", u"紅茶", u"麦茶", u"烏龍茶", u"ほうじ茶", u"ウーロン茶", u"コーヒー", u"珈琲", u"カフェオレ"}},
    {Drink, {u"水", u"お水", u"炭酸水", u"ミネラルウォーター", u"ジュース", u"オレンジジュース", u"コーラ", u"牛乳", u"豆乳", u"飲み物"}},
    {Drink, {u"ビール", u"生ビール", u"ワイン", u"赤ワイン", u"白ワイン", u"日本酒", u"お酒", u"焼酎", u"ハイボール", u"カクテル"}},
    {Video, {u"映画", u"邦画", u"洋画", u"アニメ", u"ドラマ", u"テレビ番組", u"動画", u"映像", u"番組"}},
    {Book, {u"本", u"書籍", u"電子書籍", u"小説", u"漫画", u"マンガ", u"まんが", u"雑誌", u"絵本", u"新聞"}},
    {Music, {u"音楽", u"曲", u"楽曲", u"歌", u"新曲", u"主題歌", u"サウンドトラック", u"クラシック音楽"}},
    {Game, {u"ゲーム", u"テレビゲーム", u"スマホゲーム", u"ボードゲーム", u"カードゲーム", u"オンラインゲーム"}},
    {Date, {u"今日", u"明日", u"昨日", u"明後日", u"一昨日", u"本日", u"翌日", u"当日", u"週末", u"祝日"}},
    {Date, {u"月曜", u"火曜", u"水曜", u"木曜", u"金曜", u"土曜", u"日曜"}},
    {Date, {u"月曜日", u"火曜日", u"水曜日", u"木曜日", u"金曜日", u"土曜日", u"日曜日"}},
    {Time, {u"今朝", u"今夜", u"今晩"}},
    {Clock, {u"正午", u"午前中", u"午前", u"午後"}},
    {Duration, {u"半日", u"半年", u"半月", u"数日", u"数時間", u"数分間", u"数週間", u"数ヶ月", u"数年間"}},
    {Product, {u"商品", u"製品", u"日用品", u"家電", u"パソコン", u"ノートパソコン", u"スマートフォン", u"スマホ", u"カメラ", u"イヤホン"}},
    {Product, {u"ヘッドホン", u"冷蔵庫", u"洗濯機", u"掃除機", u"文房具", u"靴", u"バッグ", u"洋服"}},
    {Activity, {u"勉強", u"練習", u"運動", u"散歩", u"仕事", u"作業", u"会議", u"打ち合わせ", u"準備", u"休憩"}},
    {Activity, {u"掃除", u"洗濯", u"買い物", u"旅行", u"予約", u"注文", u"購入", u"登録", u"検索", u"設定"}},
    {Request, {u"確認", u"連絡", u"返信", u"報告", u"相談", u"対応", u"検討", u"依頼", u"提出", u"申請"}},
    {Request, {u"ご確認", u"ご連絡", u"ご返信", u"ご報告", u"ご相談", u"ご対応", u"ご検討", u"ご依頼", u"ご提出", u"ご協力"}},
    {Request, {u"お返事", u"お知らせ", u"お手続き", u"お問い合わせ", u"お支払い", u"お申し込み", u"お見積もり"}},
};

// The index stores only offsets into kWords. It is built at compile time,
// needs no runtime initialization, and leaves empty slots to terminate misses.
constexpr std::size_t kGroupSize = kWords[0].words.size();
constexpr std::size_t kSlots = 512;
static_assert(std::size(kWords) * kGroupSize < kSlots);

constexpr std::size_t slotFor(Text word) {
    std::size_t hash = 0;
    for (char16_t c : word) hash = hash * 31 + c;
    return hash % kSlots;
}

struct WordIndex {
    std::array<std::uint16_t, kSlots> slots{};
    std::size_t longest = 0;
    bool unique = true;

    constexpr WordIndex() {
        for (std::size_t g = 0; g < std::size(kWords); ++g) {
            for (std::size_t i = 0; i < kGroupSize; ++i) {
                const Text word = kWords[g].words[i];
                if (word.empty()) break;
                if (word.size() > longest) longest = word.size();
                auto slot = slotFor(word);
                while (slots[slot]) {
                    const auto offset = slots[slot] - 1;
                    if (word == kWords[offset / kGroupSize].words[offset % kGroupSize]) unique = false;
                    slot = (slot + 1) % kSlots;
                }
                slots[slot] = static_cast<std::uint16_t>(g * kGroupSize + i + 1);
            }
        }
    }
};
constexpr WordIndex kIndex{};
static_assert(kIndex.unique, "Ambiguous surface in the basic vocabulary");

Category basicWord(Text word) {
    if (word.size() > kIndex.longest) return Unknown;
    auto slot = slotFor(word);
    while (kIndex.slots[slot]) {
        const auto offset = kIndex.slots[slot] - 1;
        const auto& group = kWords[offset / kGroupSize];
        if (word == group.words[offset % kGroupSize]) return group.category;
        slot = (slot + 1) % kSlots;
    }
    return Unknown;
}

// A row contains only the text still to be inserted. Parents are queried
// for the same particle, never as a bridge to a sibling's verb.
struct Row {
    Category category;
    Particle particle;
    std::array<Text, 6> values;

    constexpr int key() const { return category * 16 + particle; }
};
constexpr Row kRows[] = {
    {Person, Bare, {u"は", u"が", u"に", u"と", u"の", u"も"}},
    {Name, Bare, {u"さん", u"様"}},
    {Titled, Ni, {u"会う", u"伝える", u"連絡する"}},
    {Titled, To, {u"一緒に", u"話す", u"会う"}},

    {Place, Bare, {u"に", u"で", u"から", u"まで", u"へ", u"の"}},
    {Place, Ni, {u"行く", u"行って", u"着いた"}},
    {Place, He, {u"行く", u"向かう", u"行って"}},
    {Place, Kara, {u"出発", u"帰る"}},
    {Place, Made, {u"行く", u"行って", u"歩いて"}},
    {Place, NiWa, {u"行ったことが", u"行かない"}},
    {Region, Ni, {u"住んでいる", u"住む"}},
    {Region, De, {u"暮らす", u"働く"}},
    {Region, DeWa, {u"有名な", u"人気の"}},
    {Terminal, Bare, {u"から", u"まで", u"に", u"で"}},
    {Terminal, Ni, {u"着いた", u"向かっています", u"到着"}},
    {Terminal, De, {u"待ち合わせ", u"降りる", u"会おう"}},
    {Terminal, No, {u"近くに", u"近くで", u"前で"}},
    {Terminal, Kara, {u"近い", u"歩いて", u"徒歩"}},
    {School, Wo, {u"卒業する", u"卒業して", u"卒業した"}},
    {School, Ni, {u"通う", u"通っている", u"入る"}},
    {School, De, {u"勉強する", u"学ぶ"}},
    {School, No, {u"先生", u"友達", u"授業"}},
    {School, Kara, {u"帰って", u"帰る"}},
    {Medical, Ni, {u"行く", u"通う", u"電話を"}},
    {Medical, De, {u"診察を", u"検査を", u"治療を"}},
    {Medical, DeWa, {u"診察を", u"検査を"}},
    {Shop, De, {u"待ち合わせ", u"働いている"}},
    {Shop, No, {u"前で", u"近くに", u"営業時間"}},

    {Company, Bare, {u"の", u"に", u"で", u"は"}},
    {Company, Ni, {u"所属する", u"連絡する"}},
    {Company, De, {u"働く", u"働いている"}},
    {Company, To, {u"契約する", u"共同で"}},
    {Company, No, {u"代表", u"担当者"}},
    {Company, Kara, {u"連絡が", u"依頼が"}},

    {Vehicle, Bare, {u"に", u"で", u"を", u"の"}},
    {Vehicle, Wo, {u"利用する", u"降りる"}},
    {Vehicle, Ni, {u"乗る", u"乗って", u"乗った"}},
    {Vehicle, De, {u"行く", u"行ける", u"移動する"}},
    {Vehicle, Kara, {u"降りる", u"降りて"}},
    {Vehicle, NiWa, {u"乗らない", u"乗れない"}},

    {FoodDrink, Bare, {u"を", u"が", u"は", u"も"}},
    {Food, Bare, {u"を", u"食べる", u"食べたい"}},
    {Food, Ga, {u"好きです", u"美味しい", u"食べたい"}},
    {Food, Wo, {u"食べる", u"食べて", u"食べたい", u"食べました"}},
    {Food, To, {u"一緒に", u"一緒に食べる"}},
    {Food, Mo, {u"食べる", u"食べたい"}},
    {Drink, Bare, {u"を", u"飲む", u"飲みたい"}},
    {Drink, Ga, {u"好きです", u"飲みたい", u"美味しい"}},
    {Drink, Wo, {u"飲む", u"飲んで", u"飲みながら", u"飲みたい"}},
    {Drink, To, {u"一緒に", u"一緒に飲む"}},
    {Drink, Mo, {u"飲む", u"飲みたい"}},

    {Work, Bare, {u"を", u"が", u"の", u"は"}},
    {Video, Wa, {u"見ますか", u"見ましたか"}},
    {Video, Ga, {u"好きです", u"見たい"}},
    {Video, Wo, {u"見る", u"見て", u"見たり", u"見ました"}},
    {Video, Mo, {u"見ました", u"見たい"}},
    {Book, Wa, {u"読みますか", u"読みましたか"}},
    {Book, Ga, {u"好きです", u"読みたい"}},
    {Book, Wo, {u"読む", u"読んで", u"読んだり", u"読みたい"}},
    {Book, Mo, {u"読む", u"読みたい"}},
    {Music, Wa, {u"聴きますか", u"聴きましたか"}},
    {Music, Ga, {u"好きです", u"流れる"}},
    {Music, Wo, {u"聴く", u"聴いて", u"聴きながら", u"聴いたり"}},
    {Music, Mo, {u"聴く", u"聴きたい"}},
    {Game, Wa, {u"しますか", u"好きですか"}},
    {Game, Ga, {u"好きです", u"したい"}},
    {Game, Wo, {u"する", u"プレイする", u"したり"}},
    {Game, De, {u"遊ぶ", u"遊んで"}},
    {Game, Mo, {u"する", u"したい"}},

    {Time, Bare, {u"は", u"の", u"も"}},
    {Date, Bare, {u"は", u"の", u"から", u"まで"}},
    {Date, No, {u"予定は", u"ご予定は", u"朝"}},
    {Date, Kara, {u"始まる", u"また"}},
    {Date, Made, {u"です", u"お休み"}},
    {Clock, Bare, {u"に", u"から", u"まで"}},
    {Clock, Ni, {u"集合", u"出発", u"到着"}},
    {Clock, Kara, {u"開始", u"です", u"始まる"}},
    {Clock, Made, {u"です", u"営業"}},
    {Clock, NiWa, {u"着く", u"出発する"}},
    {Duration, Bare, {u"かかる", u"かかります"}},
    {Duration, Ga, {u"経った", u"過ぎた"}},
    {Duration, De, {u"終わる", u"できる"}},

    {Quantity, Bare, {u"で", u"の", u"を", u"は"}},
    {Money, Bare, {u"です", u"で", u"から"}},
    {Money, Wo, {u"支払う", u"払う"}},
    {Money, De, {u"買った", u"購入した", u"買える"}},
    {Count, Bare, {u"で", u"です", u"の"}},
    {Count, Ga, {u"必要です", u"必要"}},

    {Product, Bare, {u"を", u"の", u"が", u"は"}},
    {Product, Ga, {u"届いた", u"欲しい"}},
    {Product, Wo, {u"買う", u"購入する", u"使う"}},
    {Product, No, {u"価格", u"使い方", u"購入"}},

    {Action, Bare, {u"する", u"して", u"しました"}},
    {Action, Wo, {u"する", u"して", u"した"}},
    {Activity, Bare, {u"を", u"する", u"している"}},
    {Activity, Ga, {u"終わった", u"ある"}},
    {Activity, No, {u"ために", u"時間", u"後に"}},
    {Request, Bare, {u"ください", u"お願いします", u"ありがとうございます"}},
    {Request, Wo, {u"お願いします", u"お願いいたします"}},
    {Request, No, {u"件で", u"件について"}},
};

static_assert(2 * Row{}.values.size() <= Result{}.values.size());

constexpr bool standaloneParticle(Text value) {
    return value == kParticles[endingParticle(value)] ||
           (value.size() == 1 && value[0] >= u'ぁ' && value[0] <= u'ゖ') ||
           value == u"ほど" || value == u"くらい";
}

constexpr bool validRows() {
    int last = -1;
    for (const auto& row : kRows) {
        if (row.key() <= last || row.values.front().empty()) return false;
        for (Text value : row.values) {
            if (value.empty()) break;
            // No decorations or isolated particles outside the 13 supported entries.
            if (value.find_first_of(u"。、？！!?・ ") != Text::npos) return false;
            if (standaloneParticle(value) &&
                (row.particle != Bare || value != kParticles[endingParticle(value)])) return false;
        }
        last = row.key();
    }
    return true;
}
static_assert(validRows(), "Rows must be sorted, unique and avoid consecutive particles");

void appendRow(Result& result, Category category, Particle particle, bool include_particles) {
    const int key = category * 16 + particle;
    const auto row = std::lower_bound(std::begin(kRows), std::end(kRows), key,
                                      [](const Row& r, int k) { return r.key() < k; });
    if (row == std::end(kRows) || row->key() != key) return;
    for (Text value : row->values) {
        if (value.empty()) break;
        if (!include_particles && standaloneParticle(value)) continue;
        const auto end = result.values.begin() + result.count;
        if (std::find(result.values.begin(), end, value) == end) {
            result.values[result.count++] = value;
        }
    }
}

// Read only decimal digits, including full-width input. Keep field length
// and value bounded even for malformed dates and very long pasted strings.
constexpr bool digit(char16_t c) {
    return (u'0' <= c && c <= u'9') || (u'０' <= c && c <= u'９');
}

int takeNumber(Text& text, std::size_t limit) {
    int n = 0;
    std::size_t i = 0;
    while (i < text.size() && digit(text[i])) {
        if (i == limit) return -1;
        n = n * 10 + (text[i] - (text[i] >= u'０' ? u'０' : u'0'));
        ++i;
    }
    text.remove_prefix(i);
    return i == 0 ? -1 : n;
}

bool take(Text& text, Text prefix) {
    if (text.substr(0, prefix.size()) != prefix) return false;
    text.remove_prefix(prefix.size());
    return true;
}

bool validDate(int year, int month, int day) {
    if (day < 1 || day > 31 || month < 1 || month > 12) return false;
    if (month == 2) {
        const bool leap = !year || (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0));
        return day <= (leap ? 29 : 28);
    }
    return day <= 30 || (month != 4 && month != 6 && month != 9 && month != 11);
}

bool calendarDate(Text text) {
    const int first = takeNumber(text, 4);
    if (first <= 0) return false;
    if (text == u"日") return first <= 31;
    int year = 0, month = first;
    if (take(text, u"年")) {
        if (first < 1000) return false;
        if (text.empty()) return true;
        year = first;
        month = takeNumber(text, 2);
    }
    if (!take(text, u"月")) return false;
    if (text.empty()) return month >= 1 && month <= 12;
    const int day = takeNumber(text, 2);
    return text == u"日" && validDate(year, month, day);
}

bool clockTime(Text text) {
    const bool half_day = take(text, u"午前") || take(text, u"午後");
    const int hour = takeNumber(text, 2);
    if (hour < 0 || hour > (half_day ? 12 : 23)) return false;
    const bool colon = take(text, u":") || take(text, u"：");
    if (colon) {
        if (text.size() != 2) return false;
    } else {
        if (!take(text, u"時")) return false;
        if (text.empty() || text == u"半") return true;
    }
    const int minute = takeNumber(text, 2);
    return minute >= 0 && minute < 60 && (colon ? text.empty() : text == u"分");
}

bool number(Text text, bool grouping) {
    if (text.empty()) return false;
    std::size_t digits = 0;
    bool grouped = false;
    for (char16_t c : text) {
        if (digit(c)) {
            ++digits;
        } else if (grouping && (c == u',' || c == u'，') &&
                   digits > 0 && digits <= 3 && (!grouped || digits == 3)) {
            digits = 0;
            grouped = true;
        } else {
            return false;
        }
    }
    return !grouped || digits == 3;
}

Category structured(Text word) {
    if (!digit(word.front()) && word.front() != u'午') return Unknown;
    if (calendarDate(word)) return Date;
    if (clockTime(word)) return Clock;
    constexpr Text durations[] = {
        u"年間", u"か月", u"ヶ月", u"カ月", u"週間", u"日間", u"時間", u"時間半", u"分間", u"秒間",
    };
    for (Text suffix : durations) {
        if (ends(word, suffix) && number(word.substr(0, word.size() - suffix.size()), false))
            return Duration;
    }
    constexpr Text currencies[] = {u"円", u"万円", u"千円", u"億円", u"ドル", u"ユーロ"};
    for (Text suffix : currencies) {
        if (ends(word, suffix) && number(word.substr(0, word.size() - suffix.size()), true))
            return Money;
    }
    constexpr Text counters[] = {
        u"人", u"名", u"名様", u"個", u"つ", u"枚", u"台", u"件", u"本", u"冊", u"箱", u"組",
    };
    for (Text suffix : counters) {
        if (ends(word, suffix) && number(word.substr(0, word.size() - suffix.size()), false))
            return Count;
    }
    return Unknown;
}

// Suffix rules only apply to an uninterrupted name. An unverified kana
// prefix would match ordinary prose (e.g. お疲れ様 or たくさん).
bool nameChar(char16_t ch) {
    return (ch >= u'一' && ch <= u'\u9fff') || (ch >= u'\u3400' && ch <= u'\u4dbf') ||
           (ch >= u'ァ' && ch <= u'ヺ') || (ch >= u'A' && ch <= u'Z') ||
           (ch >= u'a' && ch <= u'z') || (ch >= u'Ａ' && ch <= u'Ｚ') ||
           (ch >= u'ａ' && ch <= u'ｚ') || ch == u'々' || ch == u'ー';
}

bool nameStem(Text text) {
    return !text.empty() && std::all_of(text.begin(), text.end(), nameChar);
}

Category markedName(Text word, bool person_hint) {
    constexpr Text titles[] = {u"さん", u"ちゃん", u"くん", u"様", u"氏", u"先生"};
    for (Text title : titles) {
        if (!ends(word, title) || word == title) continue;
        Text stem = word.substr(0, word.size() - title.size());
        if (person_hint || (nameStem(stem) && (stem.size() >= 2 || title.size() >= 2))) return Titled;
    }
    constexpr WordGroup suffixes[] = {
        {Terminal, {u"駅", u"空港", u"バス停", u"停留所", u"フェリー乗り場"}},
        {School, {u"学校", u"中学", u"高校", u"大学", u"大学院", u"幼稚園", u"保育園"}},
        {Medical, {u"病院", u"医院", u"診療所", u"クリニック"}},
        {Shop, {u"書店", u"百貨店", u"商店", u"専門店", u"販売店", u"支店", u"本店", u"薬局", u"喫茶店", u"スーパー"}},
        {Company, {u"株式会社", u"有限会社", u"合同会社", u"法人", u"協会", u"組合", u"委員会"}},
    };
    for (const auto& group : suffixes) {
        for (Text suffix : group.words) {
            if (suffix.empty()) break;
            if (ends(word, suffix) && nameStem(word.substr(0, word.size() - suffix.size())))
                return group.category;
        }
    }
    if ((take(word, u"株式会社") || take(word, u"有限会社") || take(word, u"合同会社")) &&
        nameStem(word)) return Company;
    return Unknown;
}

Category fromPos(int right_id, Text word) {
    if (right_id >= 1921 && right_id <= 1923) return Name;
    if (right_id >= 1924 && right_id <= 1928) return Region;
    if (right_id == 1929) return Company;
    if ((right_id == 2027 || right_id == 1897) && ends(word, u"駅")) return Terminal;
    return Unknown;
}

constexpr Category parent(Category c) {
    return static_cast<Category>(c / 100 * 100);
}

bool validHint(int id) {
    constexpr int last_child[] = {0, Titled, Shop, Company, Vehicle, Drink, Game, Duration, Count, Product, Request};
    return id >= 0 && id <= Request && id <= last_child[id / 100];
}

// Different parents are a veto, not another opportunity to guess. Resolve
// siblings only to their common parent except for genuine refinements.
Category combine(Category a, Category b) {
    if (a == Unknown || a == b) return b;
    if (b == Unknown) return a;
    if (parent(a) != parent(b)) return Unknown;
    if (a == parent(a)) return b;
    if (b == parent(b)) return a;
    if (parent(a) == Person) return Titled;
    if (parent(a) == Place && (a == Region || b == Region)) return a == Region ? b : a;
    return parent(a);
}

Category classify(Text noun, Category hint, int right_id) {
    if (noun.empty() || number(noun, false)) return Unknown;
    const Category pos = fromPos(right_id, noun);
    if (hint != Unknown && pos != Unknown && parent(hint) != parent(pos)) return Unknown;
    const Category evidence = combine(hint, pos);
    const Category numeric = structured(noun);
    if (numeric != Unknown) return combine(numeric, evidence);
    const Category exact = basicWord(noun);
    if (exact != Unknown) return combine(exact, evidence);
    if (endingParticle(noun) != Bare) return Unknown;

    // Verified date-format output can contain separators and weekday brackets.
    if (hint == Date) return Date;
    for (char16_t ch : noun) {
        if ((ch < u'ぁ' || ch > u'ゖ') && !digit(ch) && !nameChar(ch)) return Unknown;
    }
    return combine(markedName(noun, parent(evidence) == Person), evidence);
}

}  // namespace

Result lookup(Text key, Text previous, int category_hint, int right_id, bool include_particles) {
    if (key.empty() || !validHint(category_hint)) return {};
    Particle particle = endingParticle(key);
    Text noun = key;
    if (particle != Bare && basicWord(key) == Unknown) {
        const auto length = kParticles[particle].size();
        noun = key.size() == length ? previous : key.substr(0, key.size() - length);
    } else {
        particle = Bare;
    }

    const Category category = classify(noun, static_cast<Category>(category_hint), right_id);
    Result result;
    if (category != Unknown) {
        appendRow(result, category, particle, include_particles);
        if (category != parent(category)) {
            appendRow(result, parent(category), particle, include_particles);
        }
    }
    return result;
}

}  // namespace zero_query
