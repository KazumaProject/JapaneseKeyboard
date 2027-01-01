"""Sealed 8-Bucket Evaluation Suite (G1–G8) for Romaji/English Boundary Model v2 (CC0-1.0).

Zero overlap with AJIMEE / Anthy. All inputs AND `G6_HOLDOUT_OOV_WORDS` are strictly
isolated from training by `corpus_builder.py` Gate 1.

Uses Python stdlib ONLY.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Callable, Dict, FrozenSet, List, Sequence, Tuple

from .spec import LANG_EN, LANG_RO, LANG_SYM, normalize_spans

RO = LANG_RO
EN = LANG_EN
SYM = LANG_SYM


@dataclass(frozen=True)
class EvalCaseV2:
    bucket: str
    left_ctx: str
    raw_ascii: str
    segments: Tuple[Tuple[str, int], ...]
    pair_id: str = ""

    @property
    def spans(self) -> List[Tuple[int, int, int]]:
        raw_spans: List[Tuple[int, int, int]] = []
        pos = 0
        for piece, cls in self.segments:
            raw_spans.append((pos, pos + len(piece), cls))
            pos += len(piece)
        assert pos == len(self.raw_ascii), f"Mismatch: {self.raw_ascii!r} vs {self.segments!r}"
        return normalize_spans(raw_spans, len(self.raw_ascii))


def _norm_segs(segs: Sequence[Tuple[str, int]]) -> Tuple[Tuple[str, int], ...]:
    expanded: List[Tuple[str, int]] = []
    for piece, cls in segs:
        if not piece:
            continue
        if cls != SYM and " " in piece:
            buf: List[str] = []
            for ch in piece:
                if ch == " ":
                    if buf:
                        expanded.append(("".join(buf), cls))
                        buf.clear()
                    expanded.append((" ", SYM))
                else:
                    buf.append(ch)
            if buf:
                expanded.append(("".join(buf), cls))
        else:
            expanded.append((piece, cls))
    merged: List[Tuple[str, int]] = []
    for piece, cls in expanded:
        if merged and merged[-1][1] == cls:
            merged[-1] = (merged[-1][0] + piece, cls)
        else:
            merged.append((piece, cls))
    return tuple(merged)


def _ro(s: str, bucket: str = "G1_pure_ro", ctx: str = "") -> EvalCaseV2:
    return EvalCaseV2(bucket=bucket, left_ctx=ctx, raw_ascii=s, segments=_norm_segs(((s, RO),)))


def _en(s: str, bucket: str = "G2_pure_en", ctx: str = "") -> EvalCaseV2:
    return EvalCaseV2(bucket=bucket, left_ctx=ctx, raw_ascii=s, segments=_norm_segs(((s, EN),)))


def _mix(segs: Sequence[Tuple[str, int]], bucket: str = "G3_mixed", ctx: str = "", pair_id: str = "") -> EvalCaseV2:
    norm = _norm_segs(segs)
    return EvalCaseV2(bucket=bucket, left_ctx=ctx, raw_ascii="".join(p for p, _ in norm), segments=norm, pair_id=pair_id)


# Explicit OOV holdout words strictly excluded from corpus_builder.py AND Plan B aux LOUDS
G6_HOLDOUT_OOV_WORDS: FrozenSet[str] = frozenset({
    "deepseek", "qwen", "onnxruntime", "litert", "mediapipe", "zig", "elixir",
    "sveltekit", "obsidian", "linear", "perplexity", "copilot", "raycast",
    "ghostty", "tailscale", "duckdb", "clickhouse", "parquet", "polars",
    "pydantic", "fastapi", "ruff", "pyright", "wasmtime", "antigravity",
    "langgraph", "mistral", "grok", "barcelona", "amsterdam", "melbourne",
    "vancouver", "seattle", "stockholm", "singapore", "nvidia", "qualcomm",
    "tsmc", "airbnb", "uber", "tesla", "starbucks", "ikea", "costco",
    "patagonia", "adidas", "arcteryx", "floccinaucinihilipilification",
    "deterministically", "interoperability", "observability", "reproducibility",
    "containerized", "deserializing", "microbenchmarks", "autocompletion",
    "misconfiguration", "overengineering", "multithreading", "tokenization",
    "quantization", "distillation", "onomatopoeia", "nanotechnology",
    "uninitialized", "refactorings", "blazingly", "cryptographically",
})


def build_eval_suite_v2() -> List[EvalCaseV2]:
    cases: List[EvalCaseV2] = []

    # G1: Pure Japanese Romaji (126 cases, preserved from v1)
    pure_ro_words = [
        "konnichiwa", "arigatougozaimasu", "ohayougozaimasu", "sumimasen",
        "yoroshikuonegaishimasu", "otsukaresamadesu", "shitsureishimasu",
        "watashihanihonjindesu", "ashitahareninarutoii", "kyouhaiitenkidesu",
        "nihongowobenkyoushimasu", "kanjiwohenkansuru", "toshokandehonwokariru",
        "ekiheikimashita", "denshadekaerimasu", "basugakimasen",
        "shinkansendeosakaheiku", "hikoukidehokkaidouhe", "ramenwotabeta",
        "ramengaichibansuki", "animewomirujikan", "sushiwotabetai",
        "karaokeniikitai", "mangawokaimashita", "tokyonieki", "osakajou",
        "kyotonoomiyage", "senseinoshitsumon", "senpainoadobaisu",
        "emojiwotsukau", "kimonowokiru", "kawaiineko", "bentowotsukuru",
        "origamiwooru", "ninjanoeiga", "samurainorekishi", "sakuragakirei",
        "tanakasanhaasakara", "suzukisannirenraku", "satousangatousha",
        "ko-hi-wonomimasu", "su-pa-dekamono", "ko-dohenshuu",
        "pa-so-na-ru", "sumahodekakunin", "pasokonwooshite",
        "siwonumeru", "tiisainu", "tukuewonaraberu", "hujisannokeshiki",
        "sinbunwoyomu", "syougakkou", "tyuugakkou", "zyoushi",
        "gakkouniiku", "kittewokau", "kippuwototta", "chottomatte",
        "yattamita", "nattokushita", "zettaikatsu", "issunnosaki",
        "kinyoubinoyoru", "kin'youbinokaigi", "hon'yakuwoonegai",
        "ren'ainoohanashi", "tan'iwoshutokusuru", "shinnennnoaisatsu",
        "manninnotame", "san'en", "ichien", "gonin",
        "axtu", "yaltuta", "sorextute", "mottotaihen",
        "tabetakunai", "ikemasen", "wakaranakatta", "omoshirokatta",
        "muzukashiimondai", "kantan'nareshipi", "subarashiisakuhin",
        "atsukunarimashita", "samuinowakirai", "hayakuokiru",
        "osokumadehataraku", "isshoniikimashou",
        "wasabiwoiremasu", "matchaaisu", "tempuragaumai", "udondaisuki",
        "sobawoyuderu", "tofuyamiso", "onigiriwonigiru", "gyozawotaberu",
        "onsennihairitai", "ryokannitomaru", "izakayadenomu", "tataminouppe",
        "futondenemasu", "kotatsudegorogoro", "keigowotsukau", "hiraganadeyomu",
        "katakananihenkan", "furiganawotsukeru", "romajinyuuryoku",
        "hontounikanshashimasu", "douzooyoroshiku", "mataashitane",
        "otousannoheya", "okaasannoryouri", "imoutotokaimono",
        "tomodachitoasobu", "kazokuderyokou", "kaishadeyousu",
        "shigotogaowatta", "yasuminohiha", "denwawokakeru",
        "shashinwotoru", "ongakuwokiku", "eigawoyoyakusuru",
        "yamanonoboru", "uminiaoyogu", "kawanahori", "sorawoagaru",
    ]
    for w in pure_ro_words:
        cases.append(_ro(w, ctx="こんにちは、"))

    # G2: Pure English & Tech (153 cases, preserved from v1)
    pure_en_words = [
        ("hello", ""), ("tomorrow", ""), ("because", ""), ("implementation", ""),
        ("architecture", ""), ("benchmark", ""), ("performance", ""), ("repository", ""),
        ("deployment", ""), ("optimization", ""), ("synchronization", ""),
        ("dissatisfaction", ""), ("extraordinary", ""), ("configuration", ""),
        ("internationalization", ""), ("refactoring", ""), ("documentation", ""),
        ("useEffect", ""), ("useState", ""), ("ViewModel", ""), ("RecyclerView", ""),
        ("StateFlow", ""), ("SharedFlow", ""), ("StringBuilder", ""), ("HashMap", ""),
        ("iPhone", ""), ("iPad", ""), ("MacBook", ""), ("macOS", ""), ("GitHub", ""),
        ("PyTorch", ""), ("TensorFlow", ""), ("TypeScript", ""), ("JavaScript", ""),
        ("Kubernetes", ""), ("PostgreSQL", ""), ("SQLite", ""), ("GraphQL", ""),
        ("VSCode", ""), ("Android", ""), ("Python", ""), ("Kotlin", ""),
        ("Google", ""), ("YouTube", ""), ("ChatGPT", ""), ("OpenAI", ""),
        ("Wi-Fi", ""), ("wi-fi", ""), ("open-source", ""), ("pull-request", ""),
        ("real-time", ""), ("zero-copy", ""), ("utf-8", ""),
        ("don't", ""), ("can't", ""), ("won't", ""), ("I'm", ""), ("it's", ""),
        ("you're", ""), ("we're", ""), ("they're", ""), ("didn't", ""), ("shouldn't", ""),
        ("API", ""), ("JSON", ""), ("YAML", ""), ("HTTP", ""), ("HTTPS", ""),
        ("SQL", ""), ("CPU", ""), ("GPU", ""), ("RAM", ""), ("SSD", ""), ("LLM", ""),
        ("RAG", ""), ("SDK", ""), ("CLI", ""), ("IME", ""), ("JNI", ""), ("NDK", ""),
        ("CMake", ""), ("Gradle", ""), ("Docker", ""), ("Terraform", ""),
        ("shadcn", ""), ("llamacpp", ""), ("k8s", ""), ("i18n", ""), ("a11y", ""),
        ("smbd", ""), ("ktv4", ""), ("vllm", ""), ("bf16", ""), ("fp32", ""),
        ("int8", ""), ("qlora", ""), ("htmx", ""), ("biomejs", ""), ("turborepo", ""),
        ("drizzle", ""), ("zod", ""), ("trpc", ""), ("vitest", ""), ("playwright", ""),
        ("supabase", ""), ("cloudflare", ""), ("vercel", ""), ("cursor", ""),
        ("snake_case_name", ""), ("my_var_name", ""), ("build_target", ""),
        ("app/build.gradle", ""), ("https://github.com/org/repo", ""),
        ("user@example.com", ""), ("C++", ""), ("Next.js", ""), ("Node.js", ""),
        ("are", "how "), ("you", "how are "), ("to", "going "), ("home", "go to "),
        ("made", "it was "), ("take", "please "), ("make", "let's "), ("note", "take a "),
        ("code", "clean "), ("demo", "live "), ("no", "there is "), ("go", "let's "),
        ("on", "turn it "), ("in", "sign "), ("at", "look "), ("an", "for "),
        ("done", "almost "), ("more", "tell me "), ("some", "need "), ("name", "your "),
        ("same", "the "), ("time", "next "), ("line", "read the "), ("mine", "that is "),
        ("hope", "i "), ("mode", "dark "), ("size", "font "), ("date", "due "),
        ("rate", "hit "), ("case", "test "), ("base", "code "), ("site", "web "),
        ("here", "click "), ("come", "please "), ("move", "next "), ("save", "auto "),
    ]
    for w, ctx in pure_en_words:
        cases.append(_en(w, ctx=ctx))

    # G3: Mixed sentences (151 cases, preserved from v1)
    mixed_specs: List[Tuple[Tuple[str, int], ...]] = [
        (("kyouha", RO), ("google", EN), ("dekensaku", RO)),
        (("python", EN), ("de", RO), ("ko-do", RO), ("wokaku", RO)),
        (("react", EN), ("no", RO), ("useEffect", EN), ("wo", RO)),
        (("nihon", RO), ("apple", EN)),
        (("henkan", RO), ("api", EN)),
        (("github", EN), ("ni", RO), ("PR", EN), ("wodasu", RO)),
        (("wi-fi", EN), ("gakireta", RO)),
        (("gpt4", EN), ("deshiraberu", RO)),
        (("2026", SYM), ("nennno", RO), ("google", EN)),
        (("slack", EN), ("nituuchi", RO)),
        (("docker", EN), ("deugokasu", RO)),
        (("vscode", EN), ("wohiraku", RO)),
        (("csv", EN), ("woshutsuryoku", RO)),
        (("json", EN), ("wopa-su", RO)),
        (("android", EN), ("nokaihatsu", RO)),
        (("kotlin", EN), ("dekaku", RO)),
        (("cmake", EN), ("de", RO), ("build", EN), ("suru", RO)),
        (("youtube", EN), ("womiru", RO)),
        (("iphone", EN), ("wo", RO), ("kau", RO)),
        (("macos", EN), ("de", RO), ("test", EN), ("suru", RO)),
        (("linux", EN), ("server", EN), ("ni", RO), ("ssh", EN), ("suru", RO)),
        (("pull-request", EN), ("wo", RO), ("review", EN), ("suru", RO)),
        (("git", EN), ("de", RO), ("commit", EN), ("shita", RO)),
        (("git", EN), ("ni", RO), ("push", EN), ("suru", RO)),
        (("gradle", EN), ("no", RO), ("task", EN), ("wojikkou", RO)),
        (("python", EN), ("to", RO), ("rust", EN), ("wohikaku", RO)),
        (("pytorch", EN), ("de", RO), ("gakushuu", RO)),
        (("colab", EN), ("no", RO), ("gpu", EN), ("wotsukau", RO)),
        (("bf16", EN), ("de", RO), ("keisan", RO)),
        (("int8", EN), ("ni", RO), ("ryoushika", RO)),
        (("sqlite", EN), ("ni", RO), ("hozon", RO)),
        (("postgres", EN), ("no", RO), ("query", EN), ("wokaizen", RO)),
        (("figma", EN), ("de", RO), ("design", EN), ("suru", RO)),
        (("notion", EN), ("ni", RO), ("matomeru", RO)),
        (("zoom", EN), ("de", RO), ("meeting", EN), ("suru", RO)),
        (("discord", EN), ("de", RO), ("renraku", RO)),
        (("amazon", EN), ("de", RO), ("chuumon", RO)),
        (("twitter", EN), ("ni", RO), ("toukou", RO)),
        (("typescript", EN), ("no", RO), ("kata", RO)),
        (("nextjs", EN), ("de", RO), ("tsukuru", RO)),
        (("tailwind", EN), ("de", RO), ("styling", EN)),
        (("flutter", EN), ("app", EN), ("wo", RO), ("koushin", RO)),
        (("openapi", EN), ("no", RO), ("spec", EN)),
        (("http", EN), ("request", EN), ("wo", RO), ("okuru", RO)),
        (("https", EN), ("de", RO), ("tsunagu", RO)),
        (("websocket", EN), ("wo", RO), ("tsukau", RO)),
        (("oauth", EN), ("de", RO), ("ninshou", RO)),
        (("jwt", EN), ("token", EN), ("wo", RO), ("kenshou", RO)),
        (("yaml", EN), ("file", EN), ("wo", RO), ("yomu", RO)),
        (("markdown", EN), ("de", RO), ("memo", RO), ("suru", RO)),
        (("benchmark", EN), ("wo", RO), ("toru", RO)),
        (("latency", EN), ("wo", RO), ("herasu", RO)),
        (("memory", EN), ("leak", EN), ("wo", RO), ("kakunin", RO)),
        (("cursor", EN), ("wo", RO), ("ugokasu", RO)),
        (("branch", EN), ("wo", RO), ("kiru", RO)),
        (("merge", EN), ("shite", RO), ("push", EN), ("suru", RO)),
        (("bug", EN), ("wo", RO), ("shuusei", RO)),
        (("fix", EN), ("shita", RO)),
        (("debug", EN), ("chuudesu", RO)),
        (("deploy", EN), ("kanryou", RO)),
        (("config", EN), ("wo", RO), ("henkou", RO)),
        (("cache", EN), ("wo", RO), ("sakujo", RO)),
        (("log", EN), ("wo", RO), ("miru", RO)),
        (("error", EN), ("ga", RO), ("deta", RO)),
        (("warning", EN), ("wo", RO), ("kesu", RO)),
        (("readme", EN), ("wo", RO), ("kaku", RO)),
        (("license", EN), ("wo", RO), ("kakunin", RO)),
        (("pdf", EN), ("wo", RO), ("hiraku", RO)),
        (("png", EN), ("de", RO), ("hozon", RO)),
        (("zip", EN), ("wo", RO), ("kaitou", RO)),
        (("usb", EN), ("de", RO), ("setsuzoku", RO)),
        (("ssd", EN), ("ni", RO), ("idou", RO)),
        (("ram", EN), ("ga", RO), ("tarinai", RO)),
        (("cpu", EN), ("to", RO), ("gpu", EN), ("wohikaku", RO)),
        (("llm", EN), ("no", RO), ("suiron", RO)),
        (("rag", EN), ("de", RO), ("kensaku", RO)),
        (("gemini", EN), ("to", RO), ("claude", EN), ("wohikaku", RO)),
        (("openai", EN), ("no", RO), ("api", EN), ("wo", RO), ("yobu", RO)),
        (("chatgpt", EN), ("ni", RO), ("kiku", RO)),
        (("neovim", EN), ("de", RO), ("henshuu", RO)),
        (("terraform", EN), ("de", RO), ("kouchiku", RO)),
        (("kubernetes", EN), ("de", RO), ("unyou", RO)),
        (("cloudflare", EN), ("ni", RO), ("deploy", EN)),
        (("supabase", EN), ("to", RO), ("renkei", RO)),
        (("vercel", EN), ("de", RO), ("koukai", RO)),
        (("stripe", EN), ("de", RO), ("kessai", RO)),
        (("sentry", EN), ("de", RO), ("kanshi", RO)),
        (("grafana", EN), ("de", RO), ("kashika", RO)),
        (("k8s", EN), ("no", RO), ("pod", EN), ("wo", RO), ("miru", RO)),
        (("i18n", EN), ("ni", RO), ("taiou", RO)),
        (("a11y", EN), ("wo", RO), ("kaizen", RO)),
        (("shadcn", EN), ("de", RO), ("ui", EN), ("wo", RO), ("kumu", RO)),
        (("llamacpp", EN), ("de", RO), ("ugokasu", RO)),
        (("utf-8", EN), ("de", RO), ("hozon", RO)),
        (("c++", EN), ("de", RO), ("jissou", RO)),
        (("next.js", EN), ("no", RO), ("router", EN)),
        (("node.js", EN), ("wo", RO), ("ireta", RO)),
        (("2025", SYM), ("nen", RO), ("12", SYM), ("gatsu", RO)),
        (("100", SYM), ("en", RO), ("de", RO), ("kaeru", RO)),
        (("konnichiwa", RO), (" ", SYM), ("google", EN)),
        (("kyouha", RO), (" ", SYM), ("github", EN), (" ", SYM), ("ni", RO)),
        (("nihon", RO), ("de", RO), ("apple", EN), ("store", EN), ("ni", RO), ("iku", RO)),
        (("ashitaha", RO), (" ", SYM), ("slack", EN), (" ", SYM), ("de", RO), ("hanasu", RO)),
        (("koreha", RO), ("test", EN), ("desu", RO)),
        (("soreha", RO), ("bug", EN), ("kamo", RO)),
        (("watashino", RO), ("macbook", EN), ("ha", RO)),
        (("atarashii", RO), ("ipad", EN), ("wohoshii", RO)),
        (("saikinno", RO), ("ai", EN), ("gasugoi", RO)),
        (("honjituno", RO), ("release", EN), ("ha", RO)),
        (("jibunno", RO), ("github", EN), ("account", EN)),
        (("tsugino", RO), ("sprint", EN), ("de", RO), ("taiou", RO)),
        (("kono", RO), ("branch", EN), ("wo", RO), ("delete", EN), ("suru", RO)),
        (("dono", RO), ("endpoint", EN), ("wo", RO), ("yobu", RO)),
        (("zenbu", RO), ("unit", EN), ("test", EN), ("wo", RO), ("toosu", RO)),
        (("sudeni", RO), ("ci", EN), ("ga", RO), ("tootta", RO)),
        (("maikai", RO), ("build", EN), ("ga", RO), ("hayai", RO)),
        (("ichido", RO), ("restart", EN), ("shite", RO), ("miru", RO)),
        (("saishoni", RO), ("readme", EN), ("wo", RO), ("yonde", RO)),
        (("tsuitani", RO), ("webhook", EN), ("wo", RO), ("settei", RO)),
        (("yoruni", RO), ("backup", EN), ("wo", RO), ("jikkou", RO)),
        (("asano", RO), ("standup", EN), ("ga", RO), ("aru", RO)),
        (("gogo", RO), ("ni", RO), ("demo", EN), ("wo", RO), ("yaru", RO)),
        (("raishuu", RO), ("review", EN), ("wo", RO), ("onegai", RO)),
        (("ima", RO), ("hotfix", EN), ("wo", RO), ("dashita", RO)),
        (("chotto", RO), ("profile", EN), ("wo", RO), ("toru", RO)),
        (("hontouni", RO), ("refactor", EN), ("ga", RO), ("hitsuyou", RO)),
        (("hayaku", RO), ("staging", EN), ("ni", RO), ("ageru", RO)),
        (("yatto", RO), ("compile", EN), ("ga", RO), ("tootta", RO)),
        (("zutto", RO), ("offline", EN), ("de", RO), ("ugoku", RO)),
        (("kitto", RO), ("cache", EN), ("no", RO), ("sei", RO)),
        (("moto", RO), ("no", RO), ("version", EN), ("ni", RO), ("modosu", RO)),
        (("betsu", RO), ("no", RO), ("model", EN), ("wo", RO), ("tamesu", RO)),
        (("onaji", RO), ("schema", EN), ("wo", RO), ("tsukau", RO)),
        (("chigau", RO), ("format", EN), ("ni", RO), ("kaeru", RO)),
        (("motto", RO), ("simple", EN), ("ni", RO), ("suru", RO)),
        (("kanarazu", RO), ("checksum", EN), ("wo", RO), ("miru", RO)),
        (("tabun", RO), ("timeout", EN), ("shita", RO)),
        (("mochiron", RO), ("async", EN), ("de", RO), ("yaru", RO)),
        (("sugu", RO), ("rollback", EN), ("suru", RO)),
        (("mae", RO), ("no", RO), ("commit", EN), ("ni", RO), ("modoru", RO)),
        (("ato", RO), ("de", RO), ("squash", EN), ("suru", RO)),
        (("soko", RO), ("de", RO), ("fallback", EN), ("suru", RO)),
        (("kokoha", RO), ("mock", EN), ("wo", RO), ("tsukau", RO)),
        (("areha", RO), ("stub", EN), ("datta", RO)),
        (("nihonn", RO), ("apple", EN)),
        (("shinkansen", RO), ("de", RO), ("wi-fi", EN), ("wo", RO), ("tsukau", RO)),
        (("kaigi", RO), ("no", RO), ("url", EN), ("wo", RO), ("okuru", RO)),
        (("douga", RO), ("no", RO), ("mp4", EN), ("wo", RO), ("ageru", RO)),
        (("gazou", RO), ("no", RO), ("webp", EN), ("ni", RO), ("henkan", RO)),
        (("view", EN), ("no", RO), ("layout", EN), ("wo", RO), ("naosu", RO)),
        (("state", EN), ("wo", RO), ("reset", EN), ("suru", RO)),
    ]
    for segs in mixed_specs:
        cases.append(_mix(segs, bucket="G3_mixed"))

    # G4: Ambiguous Dual-Valid Contrastive Pairs (80 cases)
    pairs = [
        ("home", _ro("homerareru", "G4_ambiguous"), _mix((("home", EN), ("gamen", RO)), "G4_ambiguous")),
        ("take", _ro("takenoko", "G4_ambiguous"), _mix((("take", EN), ("out", EN)), "G4_ambiguous")),
        ("make", _ro("makerarenai", "G4_ambiguous"), _en("makefile", "G4_ambiguous")),
        ("note", _ro("sonote", "G4_ambiguous"), _mix((("note", EN), ("wokaku", RO)), "G4_ambiguous")),
        ("made", _ro("ekimadeikimasu", "G4_ambiguous"), _en("madeinjapan", "G4_ambiguous")),
        ("node", _ro("nanodeiku", "G4_ambiguous"), _mix((("node", EN), ("wotsukau", RO)), "G4_ambiguous")),
        ("demo", _ro("demoikimasu", "G4_ambiguous"), _mix((("demo", EN), ("woyaru", RO)), "G4_ambiguous")),
        ("are", _ro("arehadoko", "G4_ambiguous"), _en("are", "G4_ambiguous", ctx="how ")),
        ("you", _ro("youisuru", "G4_ambiguous"), _en("you", "G4_ambiguous", ctx="how are ")),
        ("ai", _ro("ainouta", "G4_ambiguous"), _mix((("AI", EN), ("de", RO)), "G4_ambiguous")),
        ("ramen", _ro("ramenwo", "G4_ambiguous"), _en("ramen shop", "G4_ambiguous", ctx="a great ")),
        ("anime", _ro("animega", "G4_ambiguous"), _en("anime", "G4_ambiguous", ctx="watching ")),
        ("name", _ro("nameraka", "G4_ambiguous"), _mix((("name", EN), ("woireru", RO)), "G4_ambiguous")),
        ("date", _ro("sodateru", "G4_ambiguous"), _mix((("date", EN), ("wo", RO), ("shitei", RO)), "G4_ambiguous")),
        ("kane", _ro("okanegaaru", "G4_ambiguous"), _en("kane", "G4_ambiguous", ctx="mr ")),
        ("mode", _ro("kodomodeha", "G4_ambiguous"), _mix((("dark", EN), ("mode", EN), ("ni", RO)), "G4_ambiguous")),
        ("time", _ro("timeitekina", "G4_ambiguous"), _en("time", "G4_ambiguous", ctx="what is the ")),
        ("mine", _ro("minewokoeru", "G4_ambiguous"), _en("mine", "G4_ambiguous", ctx="that is ")),
        ("no", _ro("honno", "G4_ambiguous"), _en("no", "G4_ambiguous", ctx="there is ")),
        ("to", _ro("anatato", "G4_ambiguous"), _en("to", "G4_ambiguous", ctx="going ")),
        ("go", _ro("gogonokaigi", "G4_ambiguous"), _en("go", "G4_ambiguous", ctx="ready to ")),
        ("me", _ro("amegafuru", "G4_ambiguous"), _en("me", "G4_ambiguous", ctx="tell ")),
        ("do", _ro("dorega", "G4_ambiguous"), _en("do", "G4_ambiguous", ctx="how do you ")),
        ("so", _ro("soreha", "G4_ambiguous"), _en("so", "G4_ambiguous", ctx="i think ")),
        ("be", _ro("tabemono", "G4_ambiguous"), _en("be", "G4_ambiguous", ctx="will ")),
        ("on", _ro("ongaku", "G4_ambiguous"), _en("on", "G4_ambiguous", ctx="turn ")),
        ("in", _ro("inuhakawaii", "G4_ambiguous"), _en("in", "G4_ambiguous", ctx="log ")),
        ("at", _ro("atama", "G4_ambiguous"), _en("at", "G4_ambiguous", ctx="look ")),
        ("sore", _ro("sorede", "G4_ambiguous"), _en("sore", "G4_ambiguous", ctx="my throat is ")),
        ("base", _ro("nobaseruyouni", "G4_ambiguous"), _mix((("code", EN), ("base", EN), ("wo", RO)), "G4_ambiguous")),
        ("site", _ro("sitemiru", "G4_ambiguous"), _mix((("site", EN), ("wo", RO), ("hiraku", RO)), "G4_ambiguous")),
        ("game", _ro("umigamewomiru", "G4_ambiguous"), _mix((("game", EN), ("no", RO), ("kaihatsu", RO)), "G4_ambiguous")),
        ("same", _ro("samegairu", "G4_ambiguous"), _en("same", "G4_ambiguous", ctx="the exact ")),
        ("tame", _ro("tameninaru", "G4_ambiguous"), _en("tame", "G4_ambiguous", ctx="wild or ")),
        ("bake", _ro("obakegaderu", "G4_ambiguous"), _en("bake", "G4_ambiguous", ctx="let's ")),
        ("mate", _ro("matenrou", "G4_ambiguous"), _en("mate", "G4_ambiguous", ctx="check ")),
        ("rate", _ro("aratenoteki", "G4_ambiguous"), _en("rate", "G4_ambiguous", ctx="hit ")),
        ("more", _ro("moreru", "G4_ambiguous"), _en("more", "G4_ambiguous", ctx="tell me ")),
        ("some", _ro("someru", "G4_ambiguous"), _en("some", "G4_ambiguous", ctx="give me ")),
        ("hate", _ro("hatenaku", "G4_ambiguous"), _en("hate", "G4_ambiguous", ctx="i really ")),
    ]
    for pid, c_ro, c_en in pairs:
        cases.append(EvalCaseV2(c_ro.bucket, c_ro.left_ctx, c_ro.raw_ascii, c_ro.segments, pair_id=pid))
        cases.append(EvalCaseV2(c_en.bucket, c_en.left_ctx, c_en.raw_ascii, c_en.segments, pair_id=pid))

    # G5 (Reference-only typo monitor; typo correction is a separate model!)
    g5_ref: List[Tuple[Tuple[str, int], ...]] = [
        (("tomorow", EN), ("nokaigi", RO)), (("gogle", EN), ("dekensaku", RO)),
        (("arigatpu", RO), ("github", EN)), (("becase", EN), ("node", RO)),
        (("pytohn", EN), ("detukuru", RO)), (("sumimasebn", RO), ("google", EN)),
        (("reacct", EN), ("no", RO), ("useEffect", EN)), (("gihub", EN), ("niokuru", RO)),
        (("dokcer", EN), ("deugokasu", RO)), (("andorid", EN), ("nokaihatsu", RO)),
        (("kotln", EN), ("dekaku", RO)), (("pytroch", EN), ("degakushuu", RO)),
        (("typsecript", EN), ("nokata", RO)), (("vscdoe", EN), ("wohiraku", RO)),
        (("slakc", EN), ("nituuchi", RO)), (("youtbe", EN), ("womiru", RO)),
        (("ipohne", EN), ("wokau", RO)), (("linxu", EN), ("de", RO), ("test", EN)),
        (("winodws", EN), ("deugoku", RO)), (("graidle", EN), ("no", RO), ("task", EN)),
        (("bechmark", EN), ("wotoru", RO)), (("latnecy", EN), ("woherasu", RO)),
        (("erorr", EN), ("gadeta", RO)), (("wanring", EN), ("wokesu", RO)),
        (("redme", EN), ("wokaku", RO)), (("kuberntes", EN), ("deunyou", RO)),
        (("supabse", EN), ("torenkei", RO)), (("vercl", EN), ("dekoukai", RO)),
        (("jibuno", RO), ("gihub", EN)), (("koreh", RO), ("tset", EN)),
    ]
    for segs in g5_ref:
        cases.append(_mix(segs, bucket="G5_typo_ref"))

    # G6: Strictly held-out OOV generalization (tech, cities, brands, long Latinate, inflections)
    g6_specs: List[Tuple[Tuple[str, int], ...]] = [
        (("deepseek", EN), ("wotsukau", RO)),
        (("qwen", EN), ("desuiron", RO)),
        (("ollama", EN), ("to", RO), ("qwen", EN), ("wotamesu", RO)),
        (("onnxruntime", EN), ("deugokasu", RO)),
        (("litert", EN), ("nihenkan", RO)),
        (("mediapipe", EN), ("dekenshutsu", RO)),
        (("zig", EN), ("dekaku", RO)),
        (("elixir", EN), ("de", RO), ("server", EN)),
        (("sveltekit", EN), ("detsukuru", RO)),
        (("obsidian", EN), ("nimatomeru", RO)),
        (("linear", EN), ("dekanri", RO)),
        (("perplexity", EN), ("deshiraberu", RO)),
        (("copilot", EN), ("niokuru", RO)),
        (("raycast", EN), ("wohiraku", RO)),
        (("ghostty", EN), ("wotsukau", RO)),
        (("tailscale", EN), ("detsunagu", RO)),
        (("duckdb", EN), ("debunseki", RO)),
        (("clickhouse", EN), ("niireru", RO)),
        (("parquet", EN), ("dehozon", RO)),
        (("polars", EN), ("deshori", RO)),
        (("pydantic", EN), ("dekenshou", RO)),
        (("fastapi", EN), ("desakusei", RO)),
        (("ruff", EN), ("de", RO), ("check", EN)),
        (("pyright", EN), ("dekata", RO)),
        (("wasmtime", EN), ("dejikkou", RO)),
        (("watashiha", RO), ("antigravity", EN), ("wotsukau", RO)),
        (("koreha", RO), ("langgraph", EN), ("deugoku", RO)),
        (("koreha", RO), ("mistral", EN), ("wotamesu", RO)),
        (("koreha", RO), ("grok", EN), ("wotsukau", RO)),
        (("barcelona", EN), ("niiku", RO)),
        (("amsterdam", EN), ("detomaru", RO)),
        (("melbourne", EN), ("nisumu", RO)),
        (("vancouver", EN), ("heiku", RO)),
        (("seattle", EN), ("noshiten", RO)),
        (("stockholm", EN), ("ryokou", RO)),
        (("singapore", EN), ("dehataraku", RO)),
        (("nvidia", EN), ("no", RO), ("gpu", EN)),
        (("qualcomm", EN), ("no", RO), ("chip", EN)),
        (("tsmc", EN), ("nokoujou", RO)),
        (("airbnb", EN), ("deyoyaku", RO)),
        (("uber", EN), ("yobu", RO)),
        (("tesla", EN), ("wokau", RO)),
        (("starbucks", EN), ("denomu", RO)),
        (("ikea", EN), ("dekau", RO)),
        (("costco", EN), ("dekaimono", RO)),
        (("patagonia", EN), ("no", RO), ("jacket", EN)),
        (("adidas", EN), ("nokutsu", RO)),
        (("arcteryx", EN), ("wokau", RO)),
        (("floccinaucinihilipilification", EN),),
        (("onomatopoeia", EN),),
        (("nanotechnology", EN),),
        (("deterministically", EN),),
        (("interoperability", EN), ("nojitsugen", RO)),
        (("observability", EN), ("wotakameru", RO)),
        (("reproducibility", EN), ("wokakuho", RO)),
        (("containerized", EN), ("sareta", RO)),
        (("uninitialized", EN), ("nohensuu", RO)),
        (("deserializing", EN), ("suru", RO)),
        (("microbenchmarks", EN), ("wotoru", RO)),
        (("autocompletion", EN), ("wokaizen", RO)),
        (("misconfiguration", EN), ("nogenin", RO)),
        (("overengineering", EN), ("wosakeru", RO)),
        (("multithreading", EN), ("dehayai", RO)),
        (("tokenization", EN), ("noshori", RO)),
        (("quantization", EN), ("woyaru", RO)),
        (("distillation", EN), ("demanabu", RO)),
        (("refactorings", EN), ("wosuru", RO)),
        (("blazingly", EN),),
        (("cryptographically", EN),),
    ]
    for segs in g6_specs:
        cases.append(_mix(segs, bucket="G6_oov_generalization"))

    # G7: Cross-language context switch & Japanese kanji left_ctx disambiguation
    g7_cases: List[EvalCaseV2] = [
        _ro("watashi", "G7_context_switch", ctx="GitHub app "),
        _ro("kyouha", "G7_context_switch", ctx="GitHub app "),
        _ro("demoikimasu", "G7_context_switch", ctx="GitHub app "),
        _mix((("demo", EN), ("woyaru", RO)), "G7_context_switch", ctx="GitHub app "),
        _ro("konnichiwa", "G7_context_switch", ctx="hello world "),
        _ro("arigatou", "G7_context_switch", ctx="hello world "),
        _ro("nihongo", "G7_context_switch", ctx="hello world "),
        _ro("sumimasen", "G7_context_switch", ctx="pull request "),
        _ro("ashitaha", "G7_context_switch", ctx="README.md "),
        _ro("tsukau", "G7_context_switch", ctx="Docker build "),
        _en("github", "G7_context_switch", ctx="今日は"),
        _en("university", "G7_context_switch", ctx="今日は"),
        _en("antigravity", "G7_context_switch", ctx="今日は"),
        _en("singapore", "G7_context_switch", ctx="来月は"),
        _en("onnxruntime", "G7_context_switch", ctx="推論は"),
        _en("home", "G7_context_switch", ctx="画面の"),
        _ro("homerareru", "G7_context_switch", ctx="先生に"),
        _en("mode", "G7_context_switch", ctx="ダーク"),
        _en("code", "G7_context_switch", ctx="ソース"),
        _en("note", "G7_context_switch", ctx="リリース"),
        _en("demo", "G7_context_switch", ctx="製品の"),
        _ro("demoikimasu", "G7_context_switch", ctx="雨だけど"),
        _en("home", "G7_context_switch", ctx="I want to "),
        _en("go", "G7_context_switch", ctx="I want to "),
        _en("make", "G7_context_switch", ctx="I want to "),
        _en("take", "G7_context_switch", ctx="I want to "),
        _mix((("kyouha", RO), (" ", SYM), ("machine", EN), (" ", SYM), ("learning", EN), (" ", SYM), ("nobenkyou", RO)), "G7_context_switch"),
        _mix((("pull", EN), (" ", SYM), ("request", EN), (" ", SYM), ("wodasu", RO)), "G7_context_switch"),
        _mix((("unit", EN), (" ", SYM), ("test", EN), (" ", SYM), ("gatootta", RO)), "G7_context_switch"),
        _mix((("open", EN), (" ", SYM), ("source", EN), (" ", SYM), ("dekoukai", RO)), "G7_context_switch"),
        _mix((("dark", EN), (" ", SYM), ("mode", EN), (" ", SYM), ("nikirikaeru", RO)), "G7_context_switch"),
        _mix((("deep", EN), (" ", SYM), ("learning", EN), (" ", SYM), ("noronbun", RO)), "G7_context_switch"),
        _en("how are you doing today", "G7_context_switch"),
        _en("i made a mistake", "G7_context_switch"),
        _en("make a note of this", "G7_context_switch"),
        _en("this is a demo", "G7_context_switch"),
        _en("go home now", "G7_context_switch"),
        _en("turn it on or off", "G7_context_switch"),
        _en("log in to the site", "G7_context_switch"),
        _en("dark mode is better", "G7_context_switch"),
    ]
    cases.extend(g7_cases)

    # G8: Everyday EN + diverse conjugated Japanese verbs + short 2-3 char acronyms
    g8_specs: List[Tuple[Tuple[str, int], ...]] = [
        (("coffee", EN), ("nomimasu", RO)), (("hotel", EN), ("nitomaru", RO)),
        (("camera", EN), ("deutsusu", RO)), (("ticket", EN), ("wokau", RO)),
        (("lunch", EN), ("wotaberu", RO)), (("dinner", EN), ("woyoyaku", RO)),
        (("schedule", EN), ("wokakunin", RO)), (("budget", EN), ("wokimeru", RO)),
        (("invoice", EN), ("wookuru", RO)), (("receipt", EN), ("womorau", RO)),
        (("refund", EN), ("woonegai", RO)), (("coupon", EN), ("wotsukau", RO)),
        (("password", EN), ("wohenkou", RO)), (("podcast", EN), ("wokiku", RO)),
        (("playlist", EN), ("wotsukuru", RO)), (("forecast", EN), ("womiru", RO)),
        (("passport", EN), ("wowasureta", RO)), (("museum", EN), ("niiku", RO)),
        (("recipe", EN), ("womiru", RO)), (("workout", EN), ("wosuru", RO)),
        (("movie", EN), ("womiru", RO)), (("music", EN), ("wokiku", RO)),
        (("office", EN), ("heiku", RO)), (("message", EN), ("wookuru", RO)),
        (("report", EN), ("wokaku", RO)), (("summary", EN), ("wotsukuru", RO)),
        (("file", EN), ("wosagasu", RO)), (("cache", EN), ("wokesu", RO)),
        (("model", EN), ("womanabu", RO)), (("error", EN), ("woherasu", RO)),
        (("pr", EN), ("wo", RO), ("merge", EN), ("suru", RO)),
        (("ui", EN), ("wonaosu", RO)), (("ux", EN), ("wokaizen", RO)),
        (("ci", EN), ("gaochita", RO)), (("db", EN), ("nihozon", RO)),
        (("os", EN), ("woko-shin", RO)), (("js", EN), ("dekaku", RO)),
        (("ts", EN), ("niikou", RO)), (("go", EN), ("dekaku", RO)),
        (("ai", EN), ("wotsukau", RO)), (("ml", EN), ("nomoderu", RO)),
        (("qa", EN), ("wotanto", RO)), (("ip", EN), ("wokakunin", RO)),
        (("id", EN), ("wohakkou", RO)), (("ok", EN), ("desu", RO)),
        (("ng", EN), ("deshita", RO)), (("vr", EN), ("gasugoi", RO)),
        (("oom", EN), ("deochita", RO)), (("mcp", EN), ("wotsukau", RO)),
        (("npu", EN), ("dehayai", RO)), (("apk", EN), ("wo", RO), ("build", EN)),
        (("ndk", EN), ("decompairu", RO)), (("jni", EN), ("deyobu", RO)),
        (("ime", EN), ("nokaihatsu", RO)),
    ]
    for segs in g8_specs:
        cases.append(_mix(segs, bucket="G8_everyday_acronyms"))

    return cases


FLICKER_TRAJECTORIES_V2: Tuple[Tuple[str, str], ...] = (
    ("", "kyouhagoogledekensaku"),
    ("", "kyouhagithubnipushsuru"),
    ("", "watashihadockerwotsukau"),
    ("", "dissatisfaction"),
    ("", "implementation"),
    ("", "arigatougozaimasu"),
    ("", "konnichiwa"),
    ("", "useEffectwo"),
    ("", "dockerdeugokasu"),
    ("", "androidnokaihatsu"),
    ("", "ramenwotabeta"),
    ("", "homerareru"),
    ("", "homegamen"),
    ("", "takenoko"),
    ("", "takeout"),
    ("", "typescript"),
    ("", "kubernetes"),
    ("", "benchmark"),
    ("", "university"),
    ("", "communication"),
    ("", "onnxruntime"),
    ("", "antigravity"),
    ("", "hotelnitomaru"),
    ("", "demowoyaru"),
    ("", "demoikimasu"),
    ("", "mochironasyncdeyaru"),
)


def _span_f1(pred: Sequence[Tuple[int, int, int]], gold: Sequence[Tuple[int, int, int]]) -> Tuple[int, int, int]:
    ps = set(pred)
    gs = set(gold)
    return len(ps & gs), len(ps), len(gs)


def _spans_to_char_lang(seq_len: int, spans: Sequence[Tuple[int, int, int]]) -> List[int]:
    out = [RO] * seq_len
    for s, e, c in spans:
        for i in range(max(0, s), min(seq_len, e)):
            out[i] = c
    return out


def evaluate_v2_predictor(
    predict_spans_fn: Callable[[str, str], List[Tuple[int, int, int]]],
    cases: Sequence[EvalCaseV2] | None = None,
    trajectories: Sequence[Tuple[str, str]] = FLICKER_TRAJECTORIES_V2,
) -> Dict[str, object]:
    if cases is None:
        cases = build_eval_suite_v2()

    by_bucket: Dict[str, List[EvalCaseV2]] = {}
    for c in cases:
        by_bucket.setdefault(c.bucket, []).append(c)

    metrics: Dict[str, object] = {}
    errors: Dict[str, List[dict]] = {}
    pair_results: Dict[str, List[bool]] = {}
    core_tp = core_pred = core_gold = core_chars = core_ok = 0

    for bname, bcases in sorted(by_bucket.items()):
        btp = bpred = bgold = bchars = bcorrect = bexact = false_en = 0
        berrs: List[dict] = []
        for c in bcases:
            pspans = normalize_spans(predict_spans_fn(c.left_ctx, c.raw_ascii), len(c.raw_ascii))
            gspans = c.spans
            tp, npred, ngold = _span_f1(pspans, gspans)
            btp += tp
            bpred += npred
            bgold += ngold
            p_ch = _spans_to_char_lang(len(c.raw_ascii), pspans)
            g_ch = _spans_to_char_lang(len(c.raw_ascii), gspans)
            ok = sum(1 for a, b in zip(p_ch, g_ch) if a == b)
            bchars += len(g_ch)
            bcorrect += ok
            if bname != "G5_typo_ref":
                core_tp += tp
                core_pred += npred
                core_gold += ngold
                core_chars += len(g_ch)
                core_ok += ok
            is_exact = (pspans == gspans)
            if is_exact:
                bexact += 1
            elif len(berrs) < 12:
                berrs.append({
                    "ctx": c.left_ctx,
                    "raw": c.raw_ascii,
                    "gold": [(c.raw_ascii[s:e], cl) for s, e, cl in gspans],
                    "pred": [(c.raw_ascii[s:e], cl) for s, e, cl in pspans],
                })
            if bname == "G1_pure_ro" and any(cl == EN for _, _, cl in pspans):
                false_en += 1
            if c.pair_id:
                pair_results.setdefault(c.pair_id, []).append(is_exact)

        prec = btp / bpred if bpred else 0.0
        rec = btp / bgold if bgold else 0.0
        f1 = (2 * prec * rec / (prec + rec)) if (prec + rec) else 0.0
        entry: Dict[str, object] = {
            "count": len(bcases),
            "exact_match": bexact / len(bcases) if bcases else 0.0,
            "span_f1": f1,
            "span_prec": prec,
            "span_rec": rec,
            "char_lang_acc": bcorrect / bchars if bchars else 0.0,
        }
        if bname == "G1_pure_ro":
            entry["false_en_rate"] = false_en / len(bcases) if bcases else 0.0
        metrics[bname] = entry
        errors[bname] = berrs

    if pair_results:
        both_ok = sum(1 for oks in pair_results.values() if len(oks) == 2 and all(oks))
        side_ok = sum(sum(1 for x in oks if x) for oks in pair_results.values())
        side_tot = sum(len(oks) for oks in pair_results.values())
        metrics["G4_pairwise"] = {
            "pairs": len(pair_results),
            "both_correct_rate": both_ok / len(pair_results),
            "side_correct_rate": side_ok / side_tot if side_tot else 0.0,
        }

    # G5b keystroke flicker replay
    flips = 0
    keystrokes = 0
    for ctx, full_raw in trajectories:
        prev_ch: List[int] = []
        for k in range(1, len(full_raw) + 1):
            cur_spans = normalize_spans(predict_spans_fn(ctx, full_raw[:k]), k)
            cur_ch = _spans_to_char_lang(k, cur_spans)
            if prev_ch:
                for p in range(max(0, len(prev_ch) - 1)):
                    if prev_ch[p] != cur_ch[p]:
                        flips += 1
            keystrokes += 1
            prev_ch = cur_ch
    metrics["G5b_flicker"] = {
        "trajectories": len(trajectories),
        "total_keystrokes": keystrokes,
        "total_prefix_flips": flips,
        "flips_per_keystroke": flips / keystrokes if keystrokes else 0.0,
    }

    op = core_tp / core_pred if core_pred else 0.0
    orr = core_tp / core_gold if core_gold else 0.0
    of1 = (2 * op * orr / (op + orr)) if (op + orr) else 0.0
    metrics["overall_core"] = {
        "span_f1": of1,
        "char_lang_acc": core_ok / core_chars if core_chars else 0.0,
    }
    metrics["sample_errors"] = errors
    return metrics
