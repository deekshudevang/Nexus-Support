# AEGIS Academic Integrity & Originality Assessment — Nexus Support Literature Survey

**Tool Inspected & Executed:** AEGIS Academic Integrity Checker (`aegis-integrity` v3.5.2 installed Python package; plugin source v3.3.2 inspected at `C:\Users\deeks\.gemini\config\plugins\aegis-integrity\`)  
**Target Document Evaluated:** `docs/research/NEXUS_SUPPORT_IEEE_LITERATURE_SURVEY.md` (`8,032` words evaluated; rendered as 12-page A4 Portrait `NEXUS_SUPPORT_IEEE_LITERATURE_SURVEY.pdf`)  
**Comparison Corpus:** `aegis_corpus/reference_abstracts.txt` (28 verified abstracts) + `--prior-works` (`docs/archive/paper/nexus_support_ieee_paper.tex`, `docs/archive/report/nexus_support_project_report.tex`)  
**Generated Report Artifact:** `docs/research/aegis_originality_report.html`

---

## 1. Capability Audit (`python -m aegis doctor` + Source Inspection)

Prior to running analysis, AEGIS source modules (`aegis/core/pipeline.py`, `aegis/detectors/ai_detector.py`, `aegis/detectors/citation.py`) and runtime environment diagnostics (`python -m aegis doctor`) were inspected. AEGIS is strictly an academic integrity, citation verification, and style-compliance pipeline—it is **not** a wireless network simulator or emergency communication engine.

| AEGIS Component | Host Status (`aegis doctor`) | What Actually Runs Locally |
|---|---|---|
| Document Parser (`DocumentParser`) | Ready | Reads `.pdf`, `.docx`, `.tex`, `.txt`, `.md`. |
| N-Gram LSH Similarity (`NGramDetector`) | Ready (corpus-limited) | Word 3-gram + character 5-gram similarity against supplied comparison files (`C:\Users\deeks\.aegis\index` empty by default). |
| Self-Plagiarism (`SelfPlagiarismDetector`) | Ready (`char` n-gram) | Character n-gram recycling against supplied `--prior-works` (SBERT paraphrase portion disabled). |
| Citation Integrity (`CitationIntegrityDetector`) | Ready (rate-limited on burst) | Crossref + DataCite REST DOI verification across IEEE references. |
| Citation Network (`CitationNetworkAnalyzer`) | Ready | OpenAlex check for predatory venues, missing DOIs, year span, venue Herfindahl index. |
| Publisher Verification (`TargetPublisherVerifier`) | Ready | Scoped checks across IEEE, ACM, Elsevier, IET, IETE, BCS. |
| Stylometric & Coherence (`StylometricAnalyzer`, `SemanticCoherenceAnalyzer`) | Ready | Burrows' Delta internal consistency + pure-Python discourse-connector/CV/MTLD AI-polish signals. |
| AI Lexical-Tell & Style Heuristics (`AIContentDetector` partial) | Partial (pure Python) | `_gpt_tell_density` and `_stylometric_ai_score` run without ML deps; **GPT-2 perplexity requires `torch`/`transformers`**. |
| Deep Neural AI Detection & Dense Paraphrase (`AIContentDetector` GPT-2, `SemanticDetector` SBERT) | **Not Installed** | `torch`, `transformers`, `sentence-transformers`, and `faiss` are missing on host (`--no-ai --no-semantic` required to bypass `ModuleNotFoundError: faiss`). |
| Experimental Watermark (`LLMWatermarkDetector`) | Ready (`EXPERIMENTAL`) | Keyless hash-approximated Kirchenbauer z-test heuristic; `affects_overall_risk = False`. |
| Math, Grammar & Guidelines (`MathFormulaChecker`, `GrammarLanguageChecker`, `GuidelineComplianceChecker`) | Ready (`regex_only` NLP) | IEEE Editorial Style Manual (2024) checks US spelling, contractions, numeric range `%`, bracket citations. |

---

## 2. Observed Execution Results

Command executed:
```powershell
python -m aegis analyze "docs/research/NEXUS_SUPPORT_IEEE_LITERATURE_SURVEY.md" `
  --corpus "<scratch>\aegis_corpus" `
  --prior-works "docs/archive/paper/nexus_support_ieee_paper.tex" `
  --prior-works "docs/archive/report/nexus_support_project_report.tex" `
  --guidelines IEEE --no-semantic --no-ai `
  --email "nexus-research@example.org" `
  --html "docs/research/aegis_originality_report.html"
```

### Summary Scorecard
- **Overall Risk:** `LOW` (`Analysis time: 73.13s`)
- **Plagiarism / Text-Overlap Score:** `0.00` (`IEEE PSPB 8.2.4.D`: `0.0%` uncredited verbatim, `0.0%` credited without quotes, `0.0%` close paraphrase against supplied corpus)
- **Self-Plagiarism / Text Recycling:** `0.7%` (`LOW`, from `nexus_support_project_report.tex`; well below COPE's `5%` disclosure threshold)
- **Stylometric Authorship Consistency:** `Consistent: Yes (score: 1.000)`, `TTR: 0.2628`, `Passive ratio: 0.06`, `Yule K: 30.17`
- **Semantic Coherence (Pure-Python AI-Polish Signal):** `Verdict: HUMAN_LIKE` (`Score: 0.001`, `Confidence: 1.00`, `Discourse connector density: 0.03`, `Sentence length CV: 2.161`, `MTLD: 192.90`)
- **Experimental LLM Watermark:** `NO_STATISTICAL_ANOMALY EXPERIMENTAL` (`affects_overall_risk: False`)
- **Citation Network & Predatory Check:** `Overall risk: LOW` (`28` references, `0.0%` self-citations, `0` predatory journal matches, `0.0%` missing DOIs, `1999–2026`, `Herfindahl = 0.093`)
- **Publisher Style Compliance (`IEEE`):** **`COMPLIANT (0 item(s) need review)`** (`Spelling variant US English: PASS`, `Contractions: PASS`, `Numeric/notation: PASS`, `Numeric-bracket citations: PASS`)
- **Grammar & Math:** `0` math notation issues; grammar quality score `0.68` (`20` US / `0` UK spellings; long-table sentence-length style note only, `0` usage advisories)

---

## 3. Verification Caveats & Methodological Limits

1. **Citation Verification Burst Rate-Limit Reconciliation:** Within the `aegis analyze` run, `9/28` references (`32%`) completed live Crossref checks inside AEGIS's concurrent `ThreadPoolExecutor` (`VALID`, `0` mismatches, `0` hallucinations) before `api.crossref.org` returned HTTP `429` for concurrent lookups, causing AEGIS to conservatively mark overall citation coverage `INCONCLUSIVE (32% verified)`. Independently, sequential REST verification in this session against `api.crossref.org` (`26/26` `CR_OK`) and `api.datacite.org` (`2/2` `DATACITE_OK`) confirmed all `28/28` (`100%`) DOIs resolve with matching titles, authors, and publication years.
2. **Corpus Scope:** N-gram similarity checks measure overlap strictly against the supplied 28-abstract corpus and prior repository files—not against paywalled full-text publisher repositories.
3. **Non-Deterministic AI Signals:** Per AEGIS design documentation and research instructions, neither `SemanticCoherenceAnalyzer`, `_gpt_tell_density`, `WatermarkMode.EXPERIMENTAL`, nor missing neural perplexity checks constitute proof of AI authorship or human authorship; they serve strictly as editorial review signals.
