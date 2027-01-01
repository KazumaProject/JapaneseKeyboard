# Romaji/English Boundary Model v2 (SMBD v2) — Third-Party Notices & Attribution

This clean-room model (`tools/boundary_v2/` and `.smbd v2` weights) is designed for permissive OSS redistribution (**MIT / Apache-2.0**) and F-Droid builds without inheriting ShareAlike (CC BY-SA) obligations from legacy application dictionaries.

It **never reads** `app/src/main/assets/english/qwerty_glide_index.dat` or `app/src/main/assets/glide/sumire_kana_v1.slm`.

## Source Code
- `tools/boundary_v2/**` and C++17 inference engine (`romaji_english_boundary_native.{h,cpp}`, `romaji_english_boundary_jni.cpp`): **MIT License** (see repository root `LICENSE`).

## Training Data, Preprocessing & Teacher Distillation Sources
| Component | Upstream Source | License | Role |
|---|---|---|---|
| Japanese/mixed web text & JA mora statistics | `HuggingFaceFW/fineweb-2` (`jpn_Jpan`) | **ODC-By 1.0** (Common Crawl ToU) | Corpus & JA 2/3-gram LM |
| English web text & EN char statistics | `HuggingFaceFW/fineweb` (`sample-10BT`) | **ODC-By 1.0** (Common Crawl ToU) | Corpus & EN 4-gram LM |
| English educational phrases | `HuggingFaceFW/fineweb-edu` (`sample-10BT`) | **ODC-By 1.0** (Common Crawl ToU) | Corpus |
| Japanese conversational text | `llm-jp/oasst2-33k-ja` | **Apache-2.0** | Corpus |
| Multilingual conversational text | `OpenAssistant/oasst2` | **Apache-2.0** | Corpus |
| Japanese morphological tokenization | `SudachiPy` & `SudachiDict-core` | **Apache-2.0** | Training preprocessing only |
| Distillation Teacher | `google/byt5-base` (or `google/byt5-small`) | **Apache-2.0** | Training-time soft marginal distillation only |
| Evaluation Suite (G1–G8) & Canonical display map | Self-authored (`tools/boundary_v2/eval_suite.py`, `micro_lm.py`) | **CC0-1.0 / MIT** | Held-out evaluation (zero AJIMEE / Anthy usage) |

## Benchmark Isolation Statement
No public Japanese Kana-Kanji conversion benchmark (AJIMEE / Anthy) is used anywhere in corpus building, LM construction, teacher training, distillation, temperature calibration, or hyperparameter selection.
