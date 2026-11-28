# App Store page draft and submission checklist

## Page text (draft)

**Name:** EnriCyte

**Tagline (one line):** Turn an Enrichr results table into a styled term–gene network in one click.

**Description**

EnriCyte builds a network straight from your Enrichr results: pathways and GO terms become nodes, linked to the genes that drove the enrichment.

- **One-click import.** Choose the table Enrichr exports (*Export entries to table*), or gseapy CSV/TSV output, and click *Create network*. Merge several libraries in one go.
- **FDR filter you can see.** Keep terms at or below an adjusted P-value (or P-value) cutoff. The dialog shows how many terms pass at 0.001, 0.01, 0.05, 0.1 and 0.25 before you commit. You can also set minimum genes per term and a top-N limit.
- **Catches damaged files.** Gene names that Excel turned into dates (SEPT2 → 2-Sep, MARCH1 → 1-Mar) are flagged. Decimal commas are never misread. Excel workbooks, PDFs and HTML error pages are refused with a reason. Conflicting duplicate rows and mixed human/mouse libraries are reported.
- **Styled automatically.** Term colour follows the actual Combined Score and term size follows gene count. Gene colour and size follow degree centrality, so genes shared by many terms stand out. Every Enrichr column is kept as a node attribute for your own mappings.
- **Scriptable.** An `enricyte import` command works from CyREST, py4cytoscape and RCy3.

Use EnrichmentMap when you want gene-set similarity networks and clustering of terms. Use this app when you want to see which genes connect your Enrichr terms.

**Categories / tags:** enrichment analysis, gene set enrichment, functional enrichment, pathway, Gene Ontology, network generation, import, Enrichr

**Details / how to use**
1. In Enrichr, open a library's *Table* view and click *Export entries to table*. Don't open and re-save the file in Excel.
2. In Cytoscape: *Apps → EnriCyte → Import Enrichr results…*
3. Add one or more files, pick the cutoff and click *Create network*.

**Resources:** source code https://github.com/Sanwid/EnriCyte · offline web version: `enricyte.html` in the same repository · bug reports: GitHub Issues · cite: https://doi.org/10.5281/zenodo.24628834

**Works with:** Cytoscape 3.10 and later (3.x).

**Author:** Sai Sanwid Pradhan

**Citation:** Pradhan, S. S. (2026). EnriCyte: Enrichr to Cytoscape. Zenodo. https://doi.org/10.5281/zenodo.24628834

**AI assistance:** EnriCyte was developed with the assistance of Claude, Anthropic's AI model. It is tested against genuine Enrichr and gseapy exports.

## Before submitting

- [x] **License.** MIT (`LICENSE` at the repository root). Add the link https://github.com/Sanwid/EnriCyte/blob/main/LICENSE on the app page.
- [ ] **Test in Cytoscape 3.10.x.** Use *Apps → App Manager → Install from File*, then import each file in `tests/real_data` once.
- [ ] **Screenshots (3–4).** (1) The import dialog with a real KEGG file loaded, showing the cutoff counts. (2) The resulting network after the layout. (3) The node table showing `degree_centrality` and the Enrichr columns. (4) Optional: a zoom on a hub gene.
- [x] **Icon.** Upload `cytoscape-app/icon/enricyte-icon-512.png` (square, transparent corners). Source SVG and 128/32 px versions are in the same folder.
- [x] **Release on GitHub.** Tag `v1.0.0` and attach `enricyte-1.0.0.jar`, so the source and the binary match.
- [ ] **Tutorial page.** The README's *Use* section with a sample file (`examples/`) is enough to start.

## How submission works

1. Go to https://apps.cytoscape.org/, open *Submit an App*, and sign in with a Google account.
2. Upload the jar. The App Store reads `Bundle-SymbolicName`, `Bundle-Name` and `Bundle-Version`. It works out the supported Cytoscape versions from the `org.cytoscape.*` version ranges in `Import-Package`, which for this app are `[3.10,4)`. The jar built by `mvn package` already has all of these.
3. Cytoscape staff approve a first submission by hand. You get an email with a link to the new app page.
4. On the app page, use *Editor Actions → Edit this page* to add the icon, description, categories, screenshots, details and links.
5. Later releases you upload to the same page go live without a new review.

Sources: Cytoscape wiki, "Submit Your App to the App Store" and "Prepare App Documentation" (both last edited in 2015, so check the live site for changes).
