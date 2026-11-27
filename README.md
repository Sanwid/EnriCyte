# Enrichr to Cytoscape

A single-file, offline browser tool that turns Enrichr enrichment results into a term–gene network you can open directly in Cytoscape.

- Pathway/term nodes are linked to their overlapping genes, making a bipartite network. Cytoscape has no true sub-nodes, so genes are separate nodes connected to each term.
- You choose the FDR (adjusted P-value) cutoff interactively. A curve shows how many terms pass at each cutoff, with preset counts at 0.001 / 0.01 / 0.05 / 0.1 / 0.25.
- Every Enrichr column is carried onto the term nodes as an attribute.
- Every export is re-read and checked against the input before download, and the tool writes a provenance report.

No install and no server. Your data never leaves your computer.

## Use

1. Open `enrichr_to_cytoscape.html` in a browser (Chrome, Edge, Firefox or Safari).
2. Drop in one or more Enrichr result tables. These are the `.txt` files from Enrichr's "Export entries to table"; gseapy CSV/TSV output also works.
3. Pick the cutoff column (adjusted P by default) and the value. A term is kept when **value ≤ cutoff (inclusive)**.
4. Optional:
   - set a minimum number of genes per term
   - set a top-N limit
   - choose which libraries to include
   - untick individual terms
   - give each term its own copy of its genes instead of sharing one node per gene
5. Click **Download everything (.zip, verified)**.

### Open in Cytoscape

**Fastest route**
1. File → Import → Network from File → `*.cyjs`. The preview layout is kept.
2. File → Import → Styles from File → `enrichr_bipartite_style.xml`.
3. Select the style **Enrichr bipartite**.

**Table route (keeps Integer column types)**
1. Import `*_edges.tsv` as a network into a **new network collection**. Set `source` as Source, `target` as Target and `interaction` as Interaction Type.
2. Import `*_nodes.tsv` as node table columns keyed on `name`.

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
| `enrichr_bipartite_style.xml` | Style: terms are rectangles sized by gene count and coloured by Combined Score; genes are circles, darker and bigger when shared by more terms |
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
python3 mutate.py        # plants 9 bugs and checks they are caught
```

Requirements: Node.js and Playwright with Chromium.

The tests drive the real HTML in headless Chromium. They compare the exported zip against an independent Python re-implementation of the selection rules, which shares no code with the tool. Latest results are in `tests/last_results.txt`.

Also checked manually: a test network was loaded in Cytoscape 3.10.5 (macOS) via CyREST. Node and edge counts, attribute values, layout positions and style mappings all matched.

## Limitations

- **Synthetic test data only.** The test inputs are synthetic, shaped like Enrichr output. Check the warnings when you load your own real exports.
- **Large networks.** Very large networks (e.g. thousands of GO terms at a loose cutoff) export fine, but Cytoscape will be slow. The preview is skipped above 3,000 nodes.
- **No term merging.** The tool does not merge redundant terms (e.g. GO parent/child). Use a top-N limit or a stricter cutoff to keep maps readable.

## Development

Edit `src/core.js` (all logic, no DOM) and `src/ui.html`. Then run `python3 src/build.py` to regenerate the single-file `enrichr_to_cytoscape.html`.
