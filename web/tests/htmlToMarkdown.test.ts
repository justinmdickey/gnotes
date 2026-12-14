// Tests for web/src/lib/htmlToMarkdown.ts. Run with: node --test tests/htmlToMarkdown.test.ts
import assert from "node:assert/strict";
import test from "node:test";
import { htmlToMarkdown } from "../src/lib/htmlToMarkdown.ts";

interface TestNode {
  nodeType: number;
  nodeName: string;
  childNodes: TestNode[];
  textContent: string;
  getAttribute(name: string): string | null;
}

function text(content: string): TestNode {
  return { nodeType: 3, nodeName: "#text", childNodes: [], textContent: content, getAttribute: () => null };
}

function element(tag: string, children: TestNode[], attrs: Record<string, string> = {}): TestNode {
  const textContent = children.map((c) => c.textContent).join("");
  return {
    nodeType: 1,
    nodeName: tag,
    childNodes: children,
    textContent,
    getAttribute: (name: string) => attrs[name] ?? null,
  };
}

function parse(html: string): TestNode {
  // Minimal parser for tests: handles simple HTML
  const body: TestNode[] = [];
  const stack: TestNode[] = [];
  const voidTags = new Set(["BR", "HR", "IMG", "INPUT"]);
  let i = 0;

  while (i < html.length) {
    if (html[i] === "<") {
      const end = html.indexOf(">", i);
      if (end === -1) break;
      const tagStr = html.slice(i + 1, end);
      i = end + 1;

      if (tagStr.startsWith("/")) {
        // Closing tag
        const tagName = tagStr.slice(1).trim().toUpperCase();
        if (stack.length > 0) {
          const parent = stack.pop()!;
          if (stack.length > 0) {
            stack[stack.length - 1].childNodes.push(parent);
          } else {
            body.push(parent);
          }
        }
      } else {
        // Opening tag
        const spaceIdx = tagStr.indexOf(" ");
        const tagName = (spaceIdx === -1 ? tagStr : tagStr.slice(0, spaceIdx)).toUpperCase();
        const attrs: Record<string, string> = {};

        if (spaceIdx !== -1) {
          const attrStr = tagStr.slice(spaceIdx + 1);
          // Match attributes: name="value", name='value', or just name (boolean attributes)
          const attrRegex = /(\w+)(?:=(?:"([^"]*)"|'([^']*)'))?/g;
          let match;
          while ((match = attrRegex.exec(attrStr)) !== null) {
            const name = match[1];
            const value = match[2] ?? match[3] ?? "";
            attrs[name] = value;
          }
        }

        const node = element(tagName, [], attrs);
        if (voidTags.has(tagName)) {
          if (stack.length > 0) {
            stack[stack.length - 1].childNodes.push(node);
          } else {
            body.push(node);
          }
        } else {
          stack.push(node);
        }
      }
    } else {
      // Text
      const nextTag = html.indexOf("<", i);
      const textStr = html.slice(i, nextTag === -1 ? html.length : nextTag);
      i = nextTag === -1 ? html.length : nextTag;

      if (textStr.trim()) {
        const node = text(textStr);
        if (stack.length > 0) {
          stack[stack.length - 1].childNodes.push(node);
        } else {
          body.push(node);
        }
      }
    }
  }

  return element("body", body);
}

test("heading", () => {
  const dom = parse("<h1>Title</h1>");
  assert.equal(htmlToMarkdown(dom).trim(), "# Title");

  const dom2 = parse("<h2>Subtitle</h2>");
  assert.equal(htmlToMarkdown(dom2).trim(), "## Subtitle");

  const dom3 = parse("<h3>Section</h3>");
  assert.equal(htmlToMarkdown(dom3).trim(), "### Section");
});

test("paragraph", () => {
  const dom = parse("<p>First paragraph</p><p>Second paragraph</p>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("First paragraph"));
  assert.ok(result.includes("Second paragraph"));
});

test("nested list", () => {
  const dom = parse("<ul><li>Item 1</li><li>Item 2<ul><li>Nested</li></ul></li></ul>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("- Item 1"));
  assert.ok(result.includes("- Item 2"));
  assert.ok(result.includes("  - Nested"));
});

test("ordered list", () => {
  const dom = parse("<ol><li>First</li><li>Second</li></ol>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("1. First"));
  assert.ok(result.includes("2. Second"));
});

test("link", () => {
  const dom = parse('<a href="https://example.com">Example</a>');
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("[Example](https://example.com)"));
});

test("link with javascript href becomes plain text", () => {
  const dom = parse('<a href="javascript:void(0)">Click</a>');
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("Click"));
  assert.ok(!result.includes("javascript:"));
});

test("bold inside a list item", () => {
  const dom = parse("<ul><li><strong>Bold item</strong></li></ul>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("- **Bold item**"));
});

test("checkbox list", () => {
  const dom = parse('<ul><li><input type="checkbox">Unchecked</li><li><input type="checkbox" checked>Checked</li></ul>');
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("- [ ] Unchecked"));
  assert.ok(result.includes("- [x] Checked"));
});

test("pre with language", () => {
  const dom = parse('<pre><code class="language-js">const x = 1;</code></pre>');
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("```js"));
  assert.ok(result.includes("const x = 1;"));
});

test("blockquote", () => {
  const dom = parse("<blockquote>Quoted text</blockquote>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("> Quoted text"));
});

test("table", () => {
  const dom = parse("<table><tr><th>Header 1</th><th>Header 2</th></tr><tr><td>Cell 1</td><td>Cell 2</td></tr></table>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("| Header 1 | Header 2 |"));
  assert.ok(result.includes("| --- | --- |"));
  assert.ok(result.includes("| Cell 1 | Cell 2 |"));
});

test("script skipped", () => {
  const dom = parse("<p>Text</p><script>var x = 1;</script><p>More</p>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("Text"));
  assert.ok(result.includes("More"));
  assert.ok(!result.includes("var x"));
});

test("italic", () => {
  const dom = parse("<em>Italic text</em>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("*Italic text*"));
});

test("strikethrough", () => {
  const dom = parse("<del>Deleted</del>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("~~Deleted~~"));
});

test("inline code", () => {
  const dom = parse("<code>inline code</code>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("`inline code`"));
});

test("line break", () => {
  const dom = parse("<p>Line 1<br>Line 2</p>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("Line 1"));
  assert.ok(result.includes("Line 2"));
});

test("horizontal rule", () => {
  const dom = parse("<p>Before</p><hr><p>After</p>");
  const result = htmlToMarkdown(dom);
  assert.ok(result.includes("Before"));
  assert.ok(result.includes("---"));
  assert.ok(result.includes("After"));
});
