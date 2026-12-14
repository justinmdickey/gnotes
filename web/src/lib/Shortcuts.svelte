<script lang="ts">
  import Dialog from "./Dialog.svelte";

  let { onclose }: { onclose: () => void } = $props();

  // The same names and order as the Linux app's list (gtk/src/ui/window.rs). macOS says ⌘ where
  // the others say Ctrl.
  const mod = navigator.platform.startsWith("Mac") ? "⌘" : "Ctrl";

  const groups: [string, { name: string; keys: string[][] }[]][] = [
    [
      "General",
      [
        { name: "New Note", keys: [[mod, "N"], ["Alt", "N"]] },
        { name: "New Notebook", keys: [[mod, "Shift", "N"]] },
        { name: "New Task", keys: [[mod, "T"], ["Alt", "T"]] },
        { name: "Search", keys: [[mod, "F"], [mod, "K"]] },
        { name: "Preferences", keys: [[mod, ","]] },
        { name: "Keyboard Shortcuts", keys: [[mod, "/"], [mod, "?"]] },
      ],
    ],
    [
      "Editing",
      [
        { name: "Undo", keys: [[mod, "Z"]] },
        { name: "Redo", keys: [[mod, "Shift", "Z"]] },
        { name: "Bold", keys: [[mod, "B"]] },
        { name: "Italic", keys: [[mod, "I"]] },
        { name: "Strikethrough", keys: [[mod, "Shift", "X"]] },
        { name: "Indent List Item", keys: [["Tab"]] },
        { name: "Outdent List Item", keys: [["Shift", "Tab"]] },
        { name: "Insert", keys: [["/"]] },
      ],
    ],
    [
      "Paragraphs",
      [
        { name: "Title", keys: [[mod, "Shift", "T"]] },
        { name: "Heading", keys: [[mod, "Shift", "H"]] },
        { name: "Subheading", keys: [[mod, "Shift", "J"]] },
        { name: "Body", keys: [[mod, "Shift", "B"]] },
        { name: "Checklist", keys: [[mod, "Shift", "L"]] },
        { name: "Bulleted List", keys: [[mod, "Shift", "8"]] },
        { name: "Numbered List", keys: [[mod, "Shift", "7"]] },
      ],
    ],
  ];
</script>

<Dialog title="Keyboard Shortcuts" onclose={onclose}>
  {#each groups as [title, rows] (title)}
    <h3 class="group-title">{title}</h3>
    <ul class="rows">
      {#each rows as row (row.name)}
        <li>
          <span class="name">{row.name}</span>
          <span class="keys">
            {#each row.keys as combo}
              <span class="combo">
                {#each combo as part, i}
                  {#if i}<span class="dim plus">+</span>{/if}
                  <kbd>{part}</kbd>
                {/each}
              </span>
            {/each}
          </span>
        </li>
      {/each}
    </ul>
  {/each}
  {#snippet actions()}
    <button onclick={onclose}>Close</button>
  {/snippet}
</Dialog>

<style>
  .rows {
    margin: 0;
    padding: 0;
    list-style: none;
  }

  .rows li {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    min-height: 36px;
    padding: 4px 6px;
  }

  .rows li + li {
    border-top: 1px solid var(--border);
  }

  .name {
    font-size: var(--text-sm);
  }

  .keys {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 4px 10px;
  }

  .combo {
    display: inline-flex;
    align-items: center;
    gap: 3px;
  }

  .plus {
    font-size: var(--text-sm);
  }

  kbd {
    padding: 2px 7px;
    background: var(--entry-bg);
    border-radius: var(--radius-sm);
    font-family: inherit;
    font-size: var(--text-sm);
    font-weight: 600;
    white-space: nowrap;
  }
</style>
