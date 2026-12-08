# VTU BCS586 Mini Project Report Format & Compliance Rules (`NEXUS SUPPORT/report`)

**Course:** `BCS586` — Mini Project (`2 Credits | 0:0:4`)  
**Programme:** Visvesvaraya Technological University (VTU), Belagavi — B.E. in Computer Science & Engineering, 5th Semester (`2022 Scheme`)  
**Evaluation:** `100% CIE` (`100 Marks`: `50%` Report + `25%` Presentation + `25%` Q&A; No SEE)  
**Target Report Document:** [`nexus_support_project_report.tex`](nexus_support_project_report.tex) $\rightarrow$ [`nexus_support_project_report.pdf`](nexus_support_project_report.pdf)

---

## 1. Mandatory Formatting Specifications

| Rule Parameter | VTU BCS586 Requirement | Status in [`nexus_support_project_report.tex`](nexus_support_project_report.tex) |
|---|---|---|
| **Paper Size & Page Count** | `25–35 Pages` (A4) | Verified `32 Pages` (A4): Cover + Roman `i–vii` + Arabic `1–24` |
| **Font Family & Sizes** | Times New Roman (`mathptmx`): Chapter Title `16pt Bold`, Headings `12pt Bold`, Body `12pt` | Enforced (`16pt Bold` chapters, `12pt Bold` headings, `12pt` body) |
| **Spacing & Alignment** | `1.5` Line Spacing, Justified body text | Enforced (`\onehalfspacing`, justified paragraphs) |
| **Margins** | Left `1.25"` (`31.75 mm`), Top/Bottom/Right `0.75"` (`19.05 mm`) | Enforced via `geometry` package |
| **Numbering** | Preliminaries: Roman (`i, ii, iii...`); Chapters 1–7+: Arabic (`1, 2, 3...`) | Enforced (`\pagenumbering{roman}` -> `\pagenumbering{arabic}`) |
| **Running Header & Footer** | Header: Project Title (Left) \| `Dept. of CSE` (Right); Footer: Institute Name (Left) \| Page No (Right) | Enforced via `fancyhdr` (`GEC, Hassan` \| `Page \thepage`) |
| **Binding Deliverables** | Hard Bound Copies (Dept, Guide, Team) + Soft Copy (PDF + Code) | Documented |

---

## 2. Required Chapter & Preliminary Structure (Exact Order)

1. **Preliminary Pages (`6–7 pages`, Roman `i–vii`):**
   - Cover Page (VTU Logo, Course Code `BCS586`, Title, USNs, Guide, Dept. of CSE, Academic Year — unnumbered)
   - Bonafide Certificate (`i` — signed spaces for Guide, Project Co-Ordinator, HoD, Principal, Examiners)
   - Student Declaration (`ii`)
   - Acknowledgement (`iii`)
   - Abstract (`iv` — `200–250` words covering Problem, Methodology, Tools, Key Result)
   - Table of Contents (`v`)
   - List of Figures, List of Tables & List of Abbreviations/Acronyms (`vi–vii`)
2. **Chapter 1: Introduction (`3–4` pages):** `1.1` Domain Overview & Background, `1.2` Problem Statement, `1.3` Objectives (`3–4` measurable goals), `1.4` Scope & Limitations, `1.5` Organization of the Report.
3. **Chapter 2: Literature Survey (`3–4` pages):** Review of `6–8` peer-reviewed IEEE/ACM/Springer/IET papers + Summary Comparison Table (`Author/Year`, `Methodology`, `Key Findings`, `Research Gaps`) linked directly to Nexus Support.
4. **Chapter 3: SRS & Feasibility (`3–4` pages):** `3.1` Existing vs. Proposed System, `3.2` Feasibility Study, `3.3` Functional Requirements (`FR1..FRn`), `3.4` Non-Functional Requirements (Security, Latency, Scalability, Zero GPS Fabrication), `3.5` Hardware & Software Specifications (exact codebase versions).
5. **Chapter 4: System Design (`4–5` pages):** `4.1` System Architecture Diagram, `4.2` DFD Level 0 & Level 1 + UML Diagrams (Use Case, Activity/Flowchart, Sequence/FSM, Crypto Envelope), `4.3` Database Schema & ER Diagram, `4.4` Module Descriptions.
6. **Chapter 5: Implementation (`4–5` pages):** `5.1` Tech Stack & Libraries, `5.2` Core Algorithms / Pseudocode / Mathematical Models, `5.3` Module-wise Implementation Workflow, `5.4` Key Core Code Snippets.
7. **Chapter 6: Testing & Results (`4–5` pages):** `6.1` Testing Strategy (Unit, Integration, Validation), `6.2` Test Case Table (`TC-ID`, `Input`, `Expected`, `Actual`, `Pass/Fail`), `6.3` Output Screenshots (captioned), `6.4` Performance Metrics & Runtime Graphs.
8. **Chapter 7: Conclusion & Future Scope (`1–2` pages):** `7.1` Summary of Achievements mapped back to Chapter 1 Objectives, `7.2` Practical Limitations, `7.3` Future Enhancements & Scalability Roadmap.
9. **References & Appendix (`2–3+` pages, unnumbered):**
   - Strictly IEEE-formatted References (`>= 8–10` verified sources)
   - **Appendix A:** User Manual
   - **Appendix B:** Individual Team Member Contribution Matrix
   - **Appendix C:** Plagiarism Similarity Report Summary (`< 15%` verified via AEGIS v3.5.2)

---

## 3. Mandatory Pre-Submission Sign-Off Checklist

- [x] Every Figure & Table is numbered by chapter (`Fig. X.Y`, `Table X.Y`) and explicitly cited in text.
- [x] Strictly 7 numbered chapters (`Chapters 1–7`) with unnumbered `References` and `Appendix` (old Ch. 4/5 split & Ch. 9 numbered References fixed).
- [x] Margins strictly `1.25"` Left (`31.75 mm`) and `0.75"` Top/Bottom/Right (`19.05 mm`), `1.5` line spacing, Times New Roman `12pt` body / `12pt Bold` headings / `16pt Bold` chapter titles.
- [ ] Certificate signed by Internal Guide BEFORE departmental hard binding.
- [x] Plagiarism similarity index verified `< 15%` via AEGIS v3.5.2 (`Plagiarism Score: 0.00`, `Overall Risk: LOW`; attached in Appendix C).
- [ ] Presentation slides (`25%` CIE) and viva Q&A (`25%` CIE) prepared alongside bound report (`50%` CIE).
