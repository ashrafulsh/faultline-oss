# Design of the web pages

## Direction

A control room at three in the morning. The room is dark, several people look at the same wall, and colour has to mean trouble. So the console is graphite and almost without colour, and only a state is allowed to stand out. The light colours are for offices, the manual and print; the switch is at the foot of the menu and the browser keeps the choice.

![A list of alarms in the dark console](gallery/alarms-1440.png)

The console uses the full width: a narrow menu, the list from edge to edge, details in a drawer at the right. There is no bar across the top, so the list gets the height. The line beside the menu is displaced at the open page, like the layers of rock at a fault. The mark beside the name is the same sign.

## Rules

1. Pages import components only from `web/src/ui`. ESLint refuses Ant Design, icon and chart imports anywhere else.
2. Colours, text sizes and layers exist only in `web/src/ui/theme.ts`. A test in `web/guards` finds them elsewhere.
3. Every pair of text and ground in both sets of colours has a contrast of 4.5 to 1 or more. `theme.test.ts` computes it.
4. `good`, `warn` and `danger` mean a state, always with an icon and a word. `primary` marks an action, a link or a selection, never a large area.
5. The page never scrolls sideways. A wide table scrolls inside its own area.
6. Each route is its own chunk of at most 150 KiB gzipped, the frame at most 450 KiB. Charts load only on pages that show one. `npm --prefix web run bundle` checks it.

## Tokens

| Token | Dark | Light | For |
|---|---|---|---|
| `canvas` | `#1C2329` | `#F2F5F7` | ground of the page, the menu and the tables |
| `surface` | `#262F36` | `#FFFFFF` | fields, drawers, dialogs, the row under the pointer |
| `ink` | `#E8EDF0` | `#1C2329` | text |
| `muted` | `#A9B5BD` | `#54626C` | second text, labels, table heads |
| `line` | `#323D46` | `#D5DCE1` | lines between rows and areas |
| `edge` | `#788791` | `#75848E` | border of a control, 3 to 1 against its ground |
| `primary` | `#8FBEE0` | `#1F5F8B` | actions, links, the open page |
| `primaryStrong` | `#B5D7EF` | `#164766` | the same under the pointer |
| `primaryTint` | `#2C3E4B` | `#E1ECF4` | ground of the open row |
| `good`, `warn`, `danger` | `#7CC49A`, `#E8B04A`, `#FF8A7A` | `#1F6B45`, `#8A5200`, `#B3261E` | states |

Text is Barlow, tables are Barlow Semi Condensed. Both were drawn after road signs and are readable from a distance; their digits have equal width in tables. The files are served from our own address. Text sizes are 13, 14, 16, 20 and 28 px, spaces 4, 8, 12, 16, 24 and 40 px.

## Parts

Start the gallery with `npm --prefix web run gallery` and open <http://127.0.0.1:21150/dev/ui>. It shows every part in every state with difficult data. It is not in the production build.

| Part | For |
|---|---|
| `AppFrame` | menu, account and the switch of colours; below 768 px the menu opens from a bar |
| `PageHeader` | title and the one main action of a page |
| `DataTable` | a list with typed columns; sort, page and open row live in the address. While the next answer loads, the old rows stay and are marked as busy |
| `FilterBar` | filters in the address; waits 300 ms after the last key |
| `StateView` | loading, empty, failed, not allowed, old data |
| `FormPage`, `FormField` | a form that shows the server's faults at their fields |
| `ConfirmAction` | only for what cannot be undone |
| `StatusTag`, `Amount`, `When`, `IdText` | one value, shown the same everywhere |
| `PartBoundary` | a part that fails does not take the page with it |

![Difficult rows](gallery/difficult-rows-1440.png)

![States of a page on a phone](gallery/states-390.png)

![A form after the server refused it, in the light colours](gallery/form-light.png)

![A confirmation that names the object and the effect](gallery/confirmation-1440.png)

## Times

`When` shows the time in the zone of the viewer and names the zone, always as year, month, day and 24 hours: `2027-01-14 03:47:09 GMT+1`. The exact time with milliseconds and the name of the zone appears under the pointer and on focus. In a table it is only under the pointer, so the open row shows the time once more in the long form.

## Lists

A second list on the same page gets a `prefix`, so each keeps its own sort, page and open row in the address. The rows of one page address are never shown at another one. A failure stays in view while the server is asked again, so the page does not flicker.

## Refused forms

`FormPage` reads a problem document (RFC 9457). For status 422 it expects one entry per fault:

```json
{
  "title": "Unprocessable Content",
  "status": 422,
  "detail": "Two fields need a change.",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "errors": [{ "pointer": "#/address", "detail": "A range ends in /0 to /32." }]
}
```

`pointer` is a JSON pointer into the request body. Several faults of one field are shown together, and the topmost field gets the focus. A fault without a matching field joins the message above the form. Status 412 means that somebody else saved first; the form then offers the newer version and keeps the typed text until it is taken. A newer answer of the server fills only a form that nobody has typed in.

## Add a part

1. Look in the gallery first. A new part needs a case that no part covers.
2. Write its test in `web/src/ui`, see it fail, then write the part and export it from `index.ts`.
3. Add it to `web/src/gallery/Gallery.tsx` in every state, with a long name, another script, a large and a negative amount, and an unknown state.
4. Run `scripts/gallery.sh --update`. It takes the pictures in a pinned browser container, so they are the same on every machine. Look at each changed picture before you commit it.

`scripts/check.sh` compares the pictures, checks each page with axe and refuses a request to another address.
