# EnriCyte — Cytoscape app

EnriCyte is a Cytoscape 3.10+ app that turns an Enrichr results table into a term–gene network in one step. It is the in-Cytoscape version of the web tool in this repository (`enricyte.html`) and follows the same rules.

## What it does

- **Import from a menu.** *Apps → EnriCyte → Import Enrichr results…* (also under *File → Import → Network*).
- **Reads Enrichr and gseapy output.** Enrichr's *Export entries to table* `.txt`, and gseapy CSV/TSV (with a `Gene_set` column). Several files can be merged; each keeps its library name.
- **FDR cutoff.** Adjusted P-value (or raw P-value) ≤ cutoff, inclusive. Counts at 0.001 / 0.01 / 0.05 / 0.1 / 0.25 are shown while you choose. Optional minimum genes per term, top-N limit, library choice.
- **Input checks.** Excel files, PDFs, gzip and HTML pages are refused with a reason. Gene names that Excel turned into dates (e.g. `1-Sep`, `2-Mar`) are flagged. Decimal commas (`0,05`) are never read as numbers. Conflicting duplicate rows, adjusted P below raw P, Overlap counts that disagree with the gene list, and mixed human/mouse libraries are reported.
- **Network.** Terms are rounded rectangles linked to their genes (circles). Gene nodes are shared by default, or copied per term.
- **Automatic style "EnriCyte bipartite".** Term colour = actual Combined Score on a linear scale (palest = lowest exported term, darkest = highest; grey = no score). Term size = number of genes. Gene colour and size = degree centrality.
- **Attributes.** Every input column is copied onto the term nodes (NA → empty). Genes get `degree` (number of exported terms that contain the gene) and `degree_centrality` (degree ÷ number of exported terms). Terms get `degree` (genes in the term) and `degree_centrality` (degree ÷ unique exported genes). The settings used are stored in the network table column `enrichr_settings`.

## Tutorial

This walkthrough uses a genuine Enrichr export that ships with the repository: [`tests/real_data/KEGG_2021_Human_table.txt`](../tests/real_data/KEGG_2021_Human_table.txt) (KEGG_2021_Human results for a 99-gene human list). Download it, or export your own table as in step 1.

1. **Export from Enrichr.** Open your results, pick a library tab, switch to the *Table* view and click *Export entries to table*. Don't open and re-save the file in Excel: Excel turns some gene names into dates.
2. **Install EnriCyte.** In Cytoscape 3.10 or later, use *Apps → App Store → Show App Store*, search for EnriCyte and install it. (Or *Apps → App Manager → Install from File…* with the jar from the GitHub release.)
3. **Open the importer.** *Apps → EnriCyte → Import Enrichr results…* (also under *File → Import → Network*).
4. **Add the file.** Click *Add files…* and choose the table. To merge libraries, add several files; each keeps its library name, and you can untick libraries in the *Libraries* list.
5. **Choose the cutoff.** The default is adjusted P-value ≤ 0.05, inclusive. The *Terms passing* row shows how many terms pass at 0.001, 0.01, 0.05, 0.1 and 0.25; click one to use it. For the sample file, 173 terms pass at 0.05.
6. **Keep it readable.** 173 terms and their genes make a dense network. For a first look, set *Keep top N terms* to 15 or 25. Top N keeps the terms with the lowest adjusted P (or P) after the cutoff.
7. **Read the checks.** The *Checks and warnings* box lists anything odd in the file: Excel-converted gene names, conflicting duplicate rows, mixed species, and so on. "No problems found." means the file passed every check.
8. **Create the network.** Click *Create network*. EnriCyte builds the network, applies the *EnriCyte bipartite* style and runs a force-directed layout.

**Reading the result**

- Rounded rectangles are terms. Darker = higher Combined Score; bigger = more genes.
- Circles are genes. Darker and bigger = the gene is in more of the exported terms (`degree_centrality`). In the sample file, MAPK1, MAPK3, PIK3CA and AKT1 are the most shared.
- Select a gene and use *Select → Nodes → First Neighbors of Selected Nodes* to see every term it belongs to.
- The Node Table holds every Enrichr column plus `degree` and `degree_centrality`, so you can build your own style mappings. The settings used are stored in the network table column `enrichr_settings`.

The same import from a script is shown under [Scripting](#scripting).

## Scripting

The app adds a command, usable from the Commands panel, CyREST, py4cytoscape or RCy3:

```
enricyte import file="/path/KEGG_2021_Human_table.txt" cutoff=0.05
```

Arguments: `file`, `moreFiles` (further paths separated by `;`), `metric` (`adjusted` or `p`), `cutoff`, `minGenes`, `topN`, `copyGenesPerTerm`, `networkName`. Over CyREST: `POST http://localhost:1234/v1/commands/enricyte/import` with a JSON body; the reply holds the network SUID, term/gene/edge counts and any warnings.

## Build

Needs Java 17+ and Maven.

```
cd cytoscape-app
mvn package
```

The app is `target/enricyte-<version>.jar`. Install it in Cytoscape with *Apps → App Manager → Install from File…*.

The Cytoscape API comes from Cytoscape's Maven repository (`nrnb-nexus.ucsd.edu`), declared in `pom.xml`.

## Tests

`mvn test` runs:

- every end-to-end case of the web tool (`../tests/run_tests.py`), including the genuine Enrichr exports in `../tests/real_data`. Expected selections come from that suite's independent Python oracle. `python3 tests/make_fixtures.py` regenerates the fixtures in `src/test/resources/cases`. The 6000-term case is too large to commit and is replaced by a generated one in `CoreUnitTest`.
- `CoreUnitTest`: column typing, reserved column names, refused file types, Excel date detection, and speed on 6000 terms.

These tests cover reading, filtering and the network model. The Cytoscape-facing part (menu, dialog, style, layout) is checked by hand in Cytoscape.

## AI assistance

EnriCyte was developed with the assistance of Claude, Anthropic's AI model. The tests above check it against genuine Enrichr and gseapy exports.
