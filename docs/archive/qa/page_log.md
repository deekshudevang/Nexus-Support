# Visual QA Page-by-Page Log

Compile verification logs:
- VTU Report (`report/nexus_support_project_report.tex` -> `report/nexus_support_project_report.pdf`): 36 PDF pages total (Cover unnumbered + Preliminaries `i–vii` + Body `1–28`). 3-pass `pdflatex` exit `0`, 0 errors, 0 Overfull boxes, 0 LaTeX/package warnings. Chapter page counts: Ch1 3 pp (`1–3`), Ch2 3 pp (`4–6`), Ch3 3 pp (`7–9`), Ch4 5 pp (`10–14`), Ch5 4 pp (`15–18`), Ch6 5 pp (`19–23`), Ch7 1 p (`24`), Refs 2 pp (`25–26`), Appendix 2 pp (`27–28`).
- IEEE Paper (`paper/nexus_support_ieee_paper.tex` -> `paper/nexus_support_ieee_paper.pdf`): 5 PDF pages total (A4 two-column IEEEtran). 3-pass `pdflatex` exit `0`, 0 errors, 0 Overfull boxes, 0 LaTeX/package warnings.

---

## Target A — VTU Project Report (`nexus_support_project_report.pdf`)

### Initial Pass Fixes Applied (before final render verification)
- Eliminated 26 `fancyhdr` headheight warnings by raising `headheight=16pt` (`headsep=13pt`) and removed invalid `a4paper` option inside `\newgeometry` on the cover page.
- Fixed Declaration signature table `badness 10000` alignment warning by replacing `tabularx` (with fixed `p{}` columns) with `tabular`.
- Fixed missing `≈` glyph rendered as blank space in `\texttt{~8.9 km}` (FR7 on p. 8 and Section 4.4 on p. 14) using `$\approx$\texttt{8.9 km}`.
- Widened Tier 2 horizontal box spacing in Fig. 4.1 (`x=1.3, 6.8, 12.3`) so bidirectional `<->` arrows do not crowd box borders.
- Enlarged physical Android screenshots (Figs. 6.1–6.4) from `height=5.6cm` to `height=7.0cm` for readable UI text.
- Added concise short LOT title for Table 6.3 (`\caption[...]{...}`) so List of Tables (`p. vi`) fits cleanly on one line.
- Expanded Fig. 6.6 latency chart from `0.60\linewidth` to `0.92\linewidth` with `\footnotesize`/`\scriptsize` labels so all axis labels, bar values, and legend text exceed effective 6pt legibility.
- Placed `\clearpage` before Appendix C so the 3rd TODO bullet no longer splits mid-sentence onto Page 28.

### Final Pass Page-by-Page Verdicts (`qa/report_pages/page-01.png` .. `page-36.png`)
- Page 1 (printed number unnumbered): [PASS] - Double-line cover border, VTU title/logo (`vtu_logo.png`), report/degree headings, Submitted By table (`4GH24CS010/029/040/060`), Guide (`Dr. Vani V G`), GEC Hassan footer block all centered within cover frame with zero clipping. - Fixed `\newgeometry{a4paper,...}` warning (`a4paper` removed).
- Page 2 (printed number i): [PASS] - Double-line border cleanly framing Bonafide Certificate, NO header and NO footer per latest user request, Karnataka emblem sharp, 3 non-duplicated signatory blocks (`Dr. Vani V G` Internal Guide & Head of Department, Dept. of CSE; `Dr. Ranganatha S` Associate Professor & Mini Project Co-Ordinator; `Dr. Girish D P` Principal, GEC Hassan centered), Examiners table left (`Name of the Examiners`, `1.`, `2.`) & flush-right (`Signature with Date`) on 1 page. - Updated signatory label and removed header/footer on `i–vii`.
- Page 3 (printed number ii, omitted): [PASS] - `STUDENT DECLARATION` centered, 2 justified paragraphs with matching team USNs, Guide/Co-Ordinator roles, Date (`December 06, 2026`), Place (`Hassan`), aligned Project Associates block; verified NO border, NO header, and NO footer (`\thispagestyle{empty}`, `\prelimborderfalse`). - Removed border, header, and footer.
- Page 4 (printed number iii): [PASS] - Double-line border cleanly outside margins, NO header and NO footer, `ACKNOWLEDGEMENT` centered, 3 justified paragraphs thanking `Dr. Girish D P`, `Dr. Vani V G`, `Dr. Ranganatha S`, right-aligned Project Associates list. - Removed header/footer; border active.
- Page 5 (printed number iv): [PASS] - Double-line border cleanly outside margins, NO header and NO footer, `ABSTRACT` centered, justified summary with verified numbers (`199` pytest / `3` skipped, `42` Vitest, `485` Android, `116.38 us` mean / `197.90 us` p95 desktop JVM preemption), Keywords block. - Removed header/footer; border active.
- Page 6 (printed number v): [PASS] - Double-line border cleanly outside margins, NO header and NO footer, `TABLE OF CONTENTS` fits cleanly on 1 page; verified entry page numbers (`vii`, Ch1 `1`, Ch2 `4`, Ch3 `7`, Ch4 `10`, Ch5 `15`, Ch6 `19`, Ch7 `24`, Refs `25`, Appendix `27`) match rendered body pages. - Removed header/footer (`plain` cleared for prelims); border active.
- Page 7 (printed number vi): [PASS] - Double-line border cleanly outside margins, NO header and NO footer, `LIST OF FIGURES` (`Fig. 4.1`–`Fig. A.1`) and `LIST OF TABLES` (`Table 2.1`–`Table A.1`) fit on 1 page; all entries match rendered page numbers (`p. 5`–`p. 28`). - Removed header/footer; border active.
- Page 8 (printed number vii): [PASS] - Double-line border cleanly outside margins, NO header and NO footer, `LIST OF ABBREVIATIONS AND ACRONYMS` 2-column bordered table (`AEAD`–`VTU`) completely inside text margins, borders closed; border turns off and header/footer restore before Chapter 1 (`Page 1`). - Removed header/footer; border active through `vii` only.
- Page 9 (printed number 1): [PASS] - `CHAPTER 1 INTRODUCTION` (`16pt` bold centered), Sections `1.1` & `1.2` (items 1–2) justified at 1.5 spacing, citations `[1]`, `[2]` sequential, footer `Page 1`. - None.
- Page 10 (printed number 2): [PASS] - `1.2` items 3–4 and `1.3 OBJECTIVES` (`O1`–`O4`) justified, `726` test breakdown (`485`, `199` + `3` skips, `42`) accurate, clean margins. - None.
- Page 11 (printed number 3): [PASS] - `1.4 SCOPE AND LIMITATIONS` (`h3d5e7f9a1b3`, 2-device physical pair boundary, `LargeScaleMeshSimTest` 4–20 nodes) and `1.5 ORGANIZATION OF THE REPORT`; chapter ends cleanly at 3 pp (`1–3`). - None.
- Page 12 (printed number 4): [PASS] - `CHAPTER 2 LITERATURE SURVEY`, Section `2.1` items 1–5 (`[3]`–`[7]`, including Crossref-verified `[3]` Chempavathy et al. 2025 & `[7]` Khalid et al. 2023), clean margins and justification. - None.
- Page 13 (printed number 5): [PASS] - Items 6–8 (`[8]`–`[10]`), Section `2.2`, `Table 2.1` centered with closed borders, caption above, all cells fit cleanly. - None.
- Page 14 (printed number 6): [PASS] - `2.2.1 Cross-Study Gap Synthesis` + 3 summary bullets, citations `[2]`–`[10]` accurate; Ch 2 finishes cleanly in 3 pp (`4–6`). - None.
- Page 15 (printed number 7): [PASS] - `CHAPTER 3 SRS AND FEASIBILITY STUDY`, `3.1`, `Table 3.1` (`Existing vs. Proposed`), `3.1.1 Feasibility Analysis`, `3.2 FUNCTIONAL REQUIREMENTS` (`FR1`). - None.
- Page 16 (printed number 8): [PASS] - `FR2`–`FR8`, `3.3 NON-FUNCTIONAL REQUIREMENTS`, `3.4` intro; `FR7` now renders `(≈8.9 km snapped cells)` properly and NFR states desktop JVM `116.38 us` / unmeasured PostGIS target. - Fixed `\texttt{~8.9 km}` -> `$\approx$\texttt{8.9 km}`.
- Page 17 (printed number 9): [PASS] - `Table 3.2` (`Hardware Specifications`) and `Table 3.3` (`Verified Software Specifications from Codebase`) cleanly bordered with exact repo versions; Ch 3 ends cleanly in 3 pp (`7–9`). - None.
- Page 18 (printed number 10): [PASS] - `CHAPTER 4 SYSTEM DESIGN`, `4.1`, `Figure 4.1` dual-tier TikZ architecture with readable labels and clean `<->` Tier 2 arrows, `4.2` intro referencing Figs. 4.2–4.8. - Widened Tier 2 node spacing (`x=1.3, 6.8, 12.3`) in Fig. 4.1.
- Page 19 (printed number 11): [PASS] - `Figure 4.2` (DFD Level 0), `Figure 4.3` (DFD Level 1), and `Figure 4.4` (UML Use Case Diagram); arrows, stick actors, and text cleanly separated inside borders. - None.
- Page 20 (printed number 12): [PASS] - `Figure 4.5` (7-lifeline UML Sequence Diagram steps 1–10), `Figure 4.6` (MeshRouter Activity Flowchart), `Figure 4.7` (6-state Dispatch FSM with HTTP 409 note); all labels legible. - None.
- Page 21 (printed number 13): [PASS] - `Figure 4.8` (Cryptographic Envelope & ECDSA Auth), `4.3` (`h3d5e7f9a1b3`, Room v17), `Figure 4.9` (ER Diagram), `Table 4.1` (Database Tables), `4.4` start. - None.
- Page 22 (printed number 14): [PASS] - `4.4 MODULE DESCRIPTIONS` remaining 3 bullets; `MapDataManager (≈8.9 km privacy grid snap...)` renders cleanly; Ch 4 ends in 5 pp (`10–14`). - Fixed `\texttt{~8.9 km}` -> `$\approx$\texttt{8.9 km}`.
- Page 23 (printed number 15): [PASS] - `CHAPTER 5 IMPLEMENTATION`, `5.1 TECH STACK` (`[11]`–`[15]`), `5.2` intro text (`[16]`, inline `pt_p` spatial formula), clean margins. - None.
- Page 24 (printed number 16): [PASS] - Equations `(5.1)`–`(5.4)` aligned, `Listing 5.1` (`MeshRouter`) & `Listing 5.2` (`GatewaySyncWorker`) framed with line numbers and no clipping, `5.3` item 1 start. - None.
- Page 25 (printed number 17): [PASS] - `5.3` steps 1–4, `5.4`, `Listing 5.3` (`RoutingTable.kt`) framed cleanly inside margins. - None.
- Page 26 (printed number 18): [PASS] - `Listings 5.4` (`AiSafetyGuard.kt`), `5.5` (`TacticalMap.jsx`), and `5.6` (`incident_service.py`) framed with line numbers and captions below; Ch 5 ends in 4 pp (`15–18`). - None.
- Page 27 (printed number 19): [PASS] - `CHAPTER 6 TESTING AND RESULTS`, `6.1 TESTING STRATEGY` (4 tiers matching items 1–4, honest physical 2-phone boundary), `6.2` intro. - None.
- Page 28 (printed number 20): [PASS] - `Table 6.1` (`TC-01`–`TC-08` incl. `TC-05` HTTP 409) closed borders & clear wrapping, `6.3 OUTPUT SCREENSHOTS` narrative + explicit TODO note for missing Web COP browser screenshots. - Enlarged Figs. 6.1–6.4 cleanly flowed them onto p. 21 without orphan captions.
- Page 29 (printed number 21): [PASS] - `Figures 6.1–6.4` rendered cleanly in 2x2 grid at `height=7.0cm`, aspect ratios preserved, captions match actual Android UI screens, `6.4` intro below. - Enlarged screenshots from `5.6cm` to `7.0cm` for readability.
- Page 30 (printed number 22): [PASS] - `Table 6.2` (`726` tests), `Figure 6.5` (test distribution bar chart), `Table 6.3` (desktop host warmup-trimmed Mean/p50/p95/Max ms), and `Figure 6.6` (`0.92\linewidth` latency chart) all crisp and readable. - Expanded `Figure 6.6` to `0.92\linewidth` with larger fonts.
- Page 31 (printed number 23): [PASS] - Continuation paragraph (`3.05–3.44 s` Windows SQLite spikes; unmeasured PostGIS target `<10 ms`) + `6.4.1 Runtime and Coverage Observations`; Ch 6 completes cleanly in 5 pp (`19–23`). - None.
- Page 32 (printed number 24): [PASS] - `CHAPTER 7 CONCLUSION AND FUTURE SCOPE`, `7.1`, `7.2` (2 smartphones, desktop JVM latency), `7.3`; fits cleanly in 1 p (`24`). - None.
- Page 33 (printed number 25): [PASS] - `REFERENCES` IEEE numbered `[1]`–`[10]` with hangindent and valid DOIs, clean margins. - None.
- Page 34 (printed number 26): [PASS] - `REFERENCES` `[11]`–`[16]` with URLs and NIST SP 800-38D DOI; Refs span 2 pp (`25–26`). - None.
- Page 35 (printed number 27): [PASS] - `APPENDIX`, `Appendix A` (Quick-Start Manual) and `Appendix B` (`Table A.1` team contribution matrix for all 4 members); zero orphan split. - Added `\clearpage` before Appendix C.
- Page 36 (printed number 28): [PASS] - `Appendix C: Plagiarism & Originality Assessment Summary`, honest `[TODO]` fields (`<15%`), and `Figure A.1` placeholder box (`figures/plagiarism_summary.png`) intact on 1 page. - None.

---

## Target B — IEEE Conference Paper (`nexus_support_ieee_paper.pdf`)

### Initial Pass Fixes Applied (before final render verification)
- Removed invented copyright/ISBN footer `\IEEEpubid{XXX-X-XXXX-XXXX-X/XX/\$XX.00 © 2026 IEEE}` and `\IEEEpubidadjcol` from Page 1.
- Fixed `Fig. 1` architecture arrow crossing `"Tier 2: Tactical Command Center"` label by moving the Tier 2 label to bottom-left (`south west`) and routing the `Gateway` dashed uplink squarely into `c2.north` (`FastAPI Backend`).
- Shortened `\text{Incidents}_{\text{org}}` to `\mathcal{I}_{\text{org}}` in Eq. `(4)` so `(4)` stays on the equation line instead of wrapping onto a blank line below.
- Fixed `10.5pt` and `12.6pt` Overfull boxes in `Listings 1` and `2` via `xleftmargin=1.4em, xrightmargin=0.4em, framexleftmargin=1.1em, framexrightmargin=0.2em`, `\noindent\begin{minipage}{\columnwidth}` on Listing 2, and concise listing captions.
- Added `\allowbreak` in `\texttt{ProductionKey\allowbreak Manager}` (Sec. III-D3) to remove a `badness 10000` word-gap river.
- Wrapped the 6-state Dispatch FSM transition chain (`PROPOSED -> ... -> COMPLETED`) inside `{\small \begin{gather*} ... \end{gather*}}` to fix the `7.75pt` Overfull box in Sec. IV-C.
- Balanced Page 5 two-column references cleanly using `\IEEEtriggeratref{8}` (replacing non-functional `\balance`).

### Final Pass Page-by-Page Verdicts (`qa/paper_pages/page-01.png` .. `page-05.png`)
- Page 1 (printed number unnumbered IEEE first page): [PASS] - Title, 5 authors (`Anu V. K.`, `Chandana C. D.`, `Deekshith G.`, `Kiran M. S.`, `Dr. Vani V. G.`), Gmail group + `[TODO: Guide Email]^2`, Abstract, Index Terms, Sec. I, and Sec. II-A cleanly two-column aligned; zero copyright/ISBN footer. - Removed `\IEEEpubid`.
- Page 2 (printed number unnumbered): [PASS] - Sec. II-B/C, `Table I` fitted cleanly within left column, `Fig. 1` dual-tier diagram with unobstructed labels and exact arrow target on `FastAPI Backend`, Sec. III-A/B/C with Eq. `(1)`–`(4)` aligned inside right column. - Moved Tier 2 label & fixed Eq. `(4)` wrap.
- Page 3 (printed number unnumbered): [PASS] - `Listing 1` framed cleanly inside left column with crisp caption, Sec. III-D (`ProductionKeyManager` balanced), Eq. `(5)`–`(7)`, Sec. IV-A/B, `Algorithm 1` fitted cleanly in right column, Sec. IV-C (2-line FSM balanced) & IV-D (`≈8.9 km`). - Fixed Listing 1 spacing, `ProductionKeyManager` river, and FSM Overfull.
- Page 4 (printed number unnumbered): [PASS] - Sec. V-A, `Table II` (`726` total passed: `199/3 skipped`, `42`, `485`), Sec. V-B, `Table III` (`0.116`–`203.21` ms desktop benchmarks), Sec. V-C + `Fig. 2(a)–(d)` readable Android UI grid + `[TODO]` Web COP note, Sec. V-D intro. - None.
- Page 5 (printed number unnumbered): [PASS] - `Listing 2` (`GET /health` JSON + concise caption) inside left column with zero overflow, Sec. VI, `Acknowledgment` (`Dr. Girish D. P.`, `Dr. Vani V. G.`, `Dr. Ranganatha S.`), and `REFERENCES` `[1]`–`[7]` left / `[8]`–`[21]` right balanced at the exact bottom height. - Fixed Listing 2 caption Overfull & balanced columns with `\IEEEtriggeratref{8}`.
