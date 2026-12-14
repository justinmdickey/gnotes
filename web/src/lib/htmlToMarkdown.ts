// Converts HTML to Markdown. Takes a parsed DOM tree, walks it, and returns Markdown text.
// Works with minimal interface: nodeType, nodeName, childNodes, textContent, getAttribute.

interface Node {
  nodeType: number;
  nodeName: string;
  childNodes: Node[];
  textContent: string;
  getAttribute(name: string): string | null;
}

const SKIP_TAGS = new Set(["SCRIPT", "STYLE", "META", "HEAD"]);
const BLOCK_TAGS = new Set(["P", "DIV", "SECTION", "ARTICLE", "HEADER", "FOOTER", "ASIDE", "MAIN"]);
const HEADING_TAGS = new Set(["H1", "H2", "H3", "H4", "H5", "H6"]);
const LIST_TAGS = new Set(["UL", "OL"]);
const LIST_ITEM_TAGS = new Set(["LI"]);
const INLINE_TAGS = new Set(["STRONG", "B", "EM", "I", "S", "DEL", "STRIKE", "CODE", "SPAN", "A"]);

/** Recursively converts an HTML DOM tree to Markdown. */
export function htmlToMarkdown(root: ParentNode): string {
  const parts: string[] = [];
  walk(root as unknown as Node, parts, 0);
  return clean(parts.join(""));
}

function walk(node: Node, out: string[], depth: number) {
  if (node.nodeType === 3) {
    // Text node
    // Runs of whitespace become one space, which is kept between words and elements
    // ("a <b>b</b>" must not become "a**b**"), but never doubled or left at a line start.
    let text = node.textContent.replace(/\s+/g, " ");
    const prev = out.length ? out[out.length - 1] : "\n";
    if (/\s$/.test(prev)) text = text.replace(/^ /, "");
    if (text) out.push(text);
    return;
  }

  if (node.nodeType !== 1) return; // Skip comments, etc.

  const tag = node.nodeName.toUpperCase();

  if (SKIP_TAGS.has(tag)) return;

  if (HEADING_TAGS.has(tag)) {
    const level = tag[1]; // "H1" -> "1", etc.
    const hashes = "#".repeat(parseInt(level));
    out.push(`\n${hashes} `);
    for (const child of node.childNodes) walk(child, out, depth);
    out.push("\n\n");
    return;
  }

  if (tag === "BR") {
    out.push("\n");
    return;
  }

  if (tag === "HR") {
    out.push("\n---\n\n");
    return;
  }

  if (tag === "BLOCKQUOTE") {
    out.push("\n");
    const lines = extractText(node).split("\n");
    for (const line of lines) {
      out.push(`> ${line}\n`);
    }
    out.push("\n");
    return;
  }

  if (tag === "PRE") {
    let lang = "";
    const codeChild = findCodeChild(node);
    if (codeChild) {
      lang = extractLanguage(codeChild) || extractLanguage(node);
    } else {
      lang = extractLanguage(node);
    }
    const fence = "```";
    out.push(`\n${fence}${lang}\n`);
    out.push(extractText(codeChild || node));
    out.push(`\n${fence}\n\n`);
    return;
  }

  if (LIST_TAGS.has(tag)) {
    const ordered = tag === "OL";
    let index = 1;
    for (const child of node.childNodes) {
      if (child.nodeType === 1 && LIST_ITEM_TAGS.has((child as Node).nodeName.toUpperCase())) {
        const item = child as Node;
        const checkbox = findCheckbox(item);
        if (checkbox) {
          const checked = checkbox.getAttribute("checked") !== null;
          out.push(`${indent(depth)}- [${checked ? "x" : " "}] `);
        } else {
          const prefix = ordered ? `${indent(depth)}${index}. ` : `${indent(depth)}- `;
          out.push(prefix);
        }
        for (const subchild of item.childNodes) walk(subchild, out, depth + 1);
        out.push("\n");
        if (ordered) index++;
      }
    }
    out.push("\n");
    return;
  }

  if (tag === "STRONG" || tag === "B") {
    out.push("**");
    for (const child of node.childNodes) walk(child, out, depth);
    out.push("**");
    return;
  }

  if (tag === "EM" || tag === "I") {
    out.push("*");
    for (const child of node.childNodes) walk(child, out, depth);
    out.push("*");
    return;
  }

  if (tag === "S" || tag === "DEL" || tag === "STRIKE") {
    out.push("~~");
    for (const child of node.childNodes) walk(child, out, depth);
    out.push("~~");
    return;
  }

  if (tag === "CODE") {
    out.push("`");
    out.push(extractText(node));
    out.push("`");
    return;
  }

  if (tag === "A") {
    const href = node.getAttribute("href");
    const text = extractText(node);
    if (href && !href.startsWith("javascript:")) {
      out.push(`[${text}](${href})`);
    } else {
      out.push(text);
    }
    return;
  }

  if (tag === "IMG") {
    // Skip images entirely
    return;
  }

  if (tag === "TABLE") {
    convertTable(node, out);
    return;
  }

  // Block-level tags: add newlines around content
  if (BLOCK_TAGS.has(tag)) {
    out.push("\n");
    for (const child of node.childNodes) walk(child, out, depth);
    out.push("\n\n");
    return;
  }

  // Unknown or inline tags: walk children
  for (const child of node.childNodes) walk(child, out, depth);
}

function findCodeChild(node: Node): Node | null {
  for (const child of node.childNodes) {
    if (child.nodeType === 1 && (child as Node).nodeName.toUpperCase() === "CODE") {
      return child as Node;
    }
  }
  return null;
}

function findCheckbox(node: Node): Node | null {
  for (const child of node.childNodes) {
    if (child.nodeType === 1) {
      const el = child as Node;
      if (el.nodeName.toUpperCase() === "INPUT" && el.getAttribute("type") === "checkbox") {
        return el;
      }
      const found = findCheckbox(el);
      if (found) return found;
    }
  }
  return null;
}

function extractLanguage(node: Node): string {
  const className = node.getAttribute("class") || "";
  const match = className.match(/language-(\w+)/);
  return match ? match[1] : "";
}

function extractText(node: Node): string {
  const parts: string[] = [];
  for (const child of node.childNodes) {
    if (child.nodeType === 3) {
      parts.push(child.textContent);
    } else if (child.nodeType === 1) {
      const tag = (child as Node).nodeName.toUpperCase();
      if (tag === "BR") {
        parts.push("\n");
      } else {
        parts.push(extractText(child as Node));
      }
    }
  }
  return parts.join("");
}

function convertTable(table: Node, out: string[]) {
  // Parsed HTML wraps rows in THEAD/TBODY/TFOOT, so look one level down too.
  const rows: Node[] = [];
  const collect = (parent: Node) => {
    for (const child of parent.childNodes) {
      if (child.nodeType !== 1) continue;
      const name = (child as Node).nodeName.toUpperCase();
      if (name === "TR") rows.push(child as Node);
      else if (name === "THEAD" || name === "TBODY" || name === "TFOOT") collect(child as Node);
    }
  };
  collect(table);

  if (rows.length === 0) return;

  // Extract cells from each row
  const data: string[][] = [];
  for (const row of rows) {
    const cells: string[] = [];
    for (const child of row.childNodes) {
      if (child.nodeType === 1) {
        const tag = (child as Node).nodeName.toUpperCase();
        if (tag === "TD" || tag === "TH") {
          cells.push(extractText(child as Node).trim());
        }
      }
    }
    data.push(cells);
  }

  if (data.length === 0) return;

  // First row is header
  const header = data[0];
  out.push("\n");
  out.push(`| ${header.join(" | ")} |\n`);
  out.push(`| ${header.map(() => "---").join(" | ")} |\n`);

  // Remaining rows
  for (let i = 1; i < data.length; i++) {
    const row = data[i];
    // Pad to header length if needed
    while (row.length < header.length) row.push("");
    out.push(`| ${row.slice(0, header.length).join(" | ")} |\n`);
  }
  out.push("\n");
}

function indent(depth: number): string {
  return "  ".repeat(depth);
}

function clean(text: string): string {
  // Collapse multiple blank lines into one
  return text.replace(/ +\n/g, "\n").replace(/\n{3,}/g, "\n\n").trim();
}
