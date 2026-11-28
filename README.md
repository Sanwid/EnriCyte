<img src="cytoscape-app/icon/enricyte-icon-128.png" alt="EnriCyte icon" width="96" align="right">

# EnriCyte (Enrichr to Cytoscape)

[![DOI](https://zenodo.org/badge/DOI/10.5281/zenodo.24628834.svg)](https://doi.org/10.5281/zenodo.24628834)

EnriCyte is a single-file, offline browser tool (plus a Cytoscape app) that turns Enrichr enrichment results into a term–gene network you can open directly in Cytoscape.

- Pathway/term nodes are linked to their overlapping genes, making a bipartite network. Cytoscape has no true sub-nodes, so genes are separate nodes connected to each term.
- You choose the FDR (adjusted P-value) cutoff interactively. A curve shows how many terms pass at each cutoff, with preset counts at 0.001 / 0.01 / 0.05 / 0.1 / 0.25.
- Every Enrichr column is carried onto the term nodes as an attribute.
- Every export is re-read and checked against the input before download, and the tool writes a provenance report.

No install and no server. Your data never leaves your computer.

## Cytoscape app

The same conversion is also available as the Cytoscape 3.10+ app **EnriCyte** in [`cytoscape-app/`](cytoscape-app/README.md). Use *Apps → EnriCyte → Import Enrichr results…* to build and style the network directly inside Cytoscape.

## Use

1. **Get the Enrichr table.**
   1. In Enrichr, open your results and pick a library tab.
   2. Switch to the *Table* view and click *Export entries to table*.
   3. Don't open and re-save the file in Excel. Excel can turn gene names such as SEPTIN2 or MARCHF1 into dates.
2. **Open `enricyte.html`** in a browser: Chrome, Edge, Firefox or Safari.
3. **Drop in one or more result tables.** gseapy CSV and TSV output also works.
4. **Choose the cutoff.** The default is adjusted P-value (FDR) ≤ 0.05, **inclusive**.
   - The curve and the preset buttons show how many terms pass at each cutoff.
   - An FDR above 0.25 triggers a warning.
5. **Optional settings:**
   - minimum genes per term
   - top-N limit
   - which libraries to include (checkboxes)
   - untick individual terms
   - give each term its own copy of its genes
   An invalid entry is highlighted and blocks export. It is never silently replaced.
6. **Click Download everything (.zip, verified).**
   - The export box first shows what will be exported: counts and settings.
   - The zip name records the cutoff and the term count, e.g. `KEGG_2021_Human_network_FDR0.05_173terms.zip`.
   - After the download, the tool confirms what was saved.

**Guard rails**
- A file identical to one already loaded is skipped.
- Selecting libraries from different species, such as human and mouse, triggers a warning. Enrichr upper-cases symbols, so for example MDM2 from both species becomes one node.

### Open in Cytoscape

**Fastest route**
1. File → Import → Network from File → `*.cyjs`. The preview layout is kept.
2. File → Import → Styles from File → `enricyte_bipartite_style.xml`.
3. Select the style **EnriCyte bipartite**.

**Table route (keeps Integer column types)**
1. Import `*_edges.tsv` as a network into a **new network collection**. Set `source` as Source, `target` as Target and `interaction` as Interaction Type.
2. Import `*_nodes.tsv` with *File → Import → Table from File*. Choose *Node Table Columns* and *To a Network Collection*, and key it on `shared name` (network) = `name` (file). Choosing *To selected networks only* with no network selected fails with "Please select at least one network".

Cytoscape reads every number in a `.cyjs` file as Double, so whole-number columns such as `Rank` arrive as decimals in the fast route. The values themselves are identical in both routes.

### Colours

Term colour follows the **actual Combined Score** on a linear scale. The lowest exported term is palest (`#f6c9a8`) and the highest is darkest (`#b8361a`). The legend and `_REPORT.txt` state the exact values at both ends. Terms without a Combined Score are grey. Term size is the number of overlapping genes. Gene colour follows degree centrality (see below).

Combined Score is usually right-skewed, so a few very high terms can make the rest look similar. The raw `combined_score` column is on every term node if you want to remap it in Cytoscape.

### Gene degree

Degree is computed on the **exported** network, so it changes with the cutoff, filters and libraries.

| Attribute | Gene node | Term node |
|---|---|---|
| `degree` | Number of exported terms containing the gene | Number of genes in the term |
| `degree_centrality` | degree ÷ number of exported terms | degree ÷ number of unique exported genes |

This is bipartite normalisation: degree divided by the size of the opposite node set. It matches `networkx.bipartite.degree_centrality`.

Gene colour follows `degree_centrality` on a linear scale of the actual value. The legend shows the range. In per-term-copy mode, each gene copy carries its gene symbol's values.

### What the zip contains

| File | Contents |
|---|---|
| `*.cyjs` | Network with layout and all node and edge attributes |
| `enricyte_bipartite_style.xml` | Style: terms are rectangles sized by gene count and coloured by Combined Score; genes are circles, darker and bigger when shared by more terms |
| `*_edges.tsv` | One row per term–gene pair, with P, adjusted P, combined score and odds ratio |
| `*_nodes.tsv` | One row per node. Term rows carry every original Enrichr column, plus `overlap_k`, `term_set_size` and `gene_ratio` |
| `*_filtered_terms.tsv` | The passing Enrichr rows, exactly as they appear in the input |
| `*_REPORT.txt` | Input files with SHA-256, the exact selection rule, each excluded term and the reason, all input warnings, verification results, and SHA-256 of every output |

## Input validation

**Rejected, with a reason:**
- Excel `.xlsx`/`.xls`, gzip, PDF and other binary files
- HTML pages
- empty or header-only files
- duplicate column names
- missing Term or Genes column
- no P-value or adjusted P-value column

**Excluded and listed:**
- rows with the wrong number of columns
- empty Term or Genes
- P-values that are missing, `NA`, out of range or not a number. A comma decimal such as `0,05` is treated as invalid and is never misread.
- terms that appear twice with *different* values; both copies are dropped

**Flagged but kept as written:**
- gene names that Excel converted to dates or numbers (`1-Sep`, `2-Mar`, …)
- the same gene in different capitalisation (`TP53` vs `Tp53`)
- an Overlap count that doesn't match the gene list
- an adjusted P smaller than the raw P
- repeated genes within a term (these are collapsed)
- merging several libraries. Enrichr controls FDR within each library, not across them.

**Handled:** UTF-8 with or without BOM, UTF-16 (Excel "Unicode Text"), Windows-1252, and CRLF / LF / CR line endings.

## Tests

```
cd tests
python3 run_tests.py     # 31 end-to-end cases
python3 mutate.py        # plants 10 bugs and checks they are caught
```

Requirements: Node.js and Playwright with Chromium.

The tests drive the real HTML in headless Chromium. They compare the exported zip against an independent Python re-implementation of the selection rules, which shares no code with the tool. Latest results are in `tests/last_results.txt`.

Also checked manually: a test network was loaded in Cytoscape 3.10.5 (macOS) via CyREST. Node and edge counts, attribute values, layout positions and style mappings all matched.

## Limitations

- **Genuine exports cover one gene list.** `tests/real_data` holds genuine Enrichr API exports, fetched 2026-11-27 for one 99-gene human list and one 34-gene mouse list. They cover KEGG_2021_Human, GO_Biological_Process_2023, Reactome_2022, MSigDB_Hallmark_2020, KEGG_2019_Mouse and mouse GO BP, plus gseapy 1.3.2 output. Other libraries and future Enrichr format changes are not covered, so read the load messages for your own files.
- **Excel round-trip is simulated.** The test covers CRLF line endings, Windows-1252 encoding, dates and E-notation. It has not been produced by real Excel.
- **Large networks.** Very large networks (e.g. thousands of GO terms at a loose cutoff) export fine, but Cytoscape will be slow. The preview is skipped above 3,000 nodes.
- **No term merging.** The tool does not merge redundant terms (e.g. GO parent/child). Use a top-N limit or a stricter cutoff to keep maps readable.

## Development

Edit `src/core.js` (all logic, no DOM) and `src/ui.html`. Then run `python3 src/build.py` to regenerate the single-file `enricyte.html`.

## License and citation

MIT License, copyright (c) 2026 Sai Sanwid Pradhan. See [LICENSE](LICENSE). To cite this software, use [CITATION.cff](CITATION.cff) (GitHub shows a "Cite this repository" button). Releases are archived on Zenodo using [.zenodo.json](.zenodo.json).

Please cite:

> Pradhan, S. S. (2026). *EnriCyte: Enrichr to Cytoscape* (Version 1.0.0) [Computer software]. Zenodo. https://doi.org/10.5281/zenodo.24628834

This DOI always resolves to the latest version. Zenodo lists a separate DOI for each release.

## AI assistance

EnriCyte (the web tool and the Cytoscape app) was developed with the assistance of Claude, Anthropic's AI model. It is tested against genuine Enrichr and gseapy exports (see `tests/` and `cytoscape-app/src/test`).
