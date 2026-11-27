# Inlines core.js into ui.html to produce the single-file tool.
import pathlib
d = pathlib.Path(__file__).parent
ui = (d / "ui.html").read_text(); core = (d / "core.js").read_text()
assert ui.count("/*__CORE__*/") == 1 and "</script" not in core
(d.parent / "enrichr_to_cytoscape.html").write_text(ui.replace("/*__CORE__*/", core))
print("built")
