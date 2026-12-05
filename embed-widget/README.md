# Embeddable assistant widget

`widget.js` is a dependency-free script that adds a floating chat button to any website. Visitors
ask questions, and the widget shows answers from the organization's knowledge base as they are
written, with numbered citations ([1]) and a list of the pages used. Each source opens its cited
page.

## Embedding

Copy the snippet from **Dashboard → Assistant** (or `GET /api/dashboard/assistant`, field
`embed.script`) and paste it before `</body>`:

```html
<script src="http://localhost:8080/widget.js" data-assistant-token="ast_..." async></script>
```

The backend serves `widget.js` at `/widget.js` (Maven copies this file into the backend's static
resources at build time, so this folder is the single source). The widget sends questions to the
same origin it was loaded from, so the snippet needs nothing but the token.

| Attribute | Required | Purpose |
|---|---|---|
| `data-assistant-token` | yes | The organization's public assistant token |
| `data-api-base` | no | Backend URL, if it differs from where `widget.js` is served |
| `data-title` | no | Header title (default: "Ask *organization name*") |
| `data-color` | no | Accent colour, any CSS colour (default `#2563eb`) |
| `data-position` | no | `right` (default) or `left` |

**Alternative: iframe.** `embed.iframe` embeds the standalone assistant page
(`{APP_BASE_URL}/assistant/{token}`, built with the React frontend) in an `<iframe>`.

If the token is regenerated in the dashboard, the old token stops working immediately; update the
snippet on your site.

## Design notes

- Renders inside a Shadow DOM: the host page's CSS can't restyle it, and its CSS can't leak out.
- Answers are built as DOM nodes from the text (paragraphs, lists, bold, citations), never with
  `innerHTML`, so model output can't inject markup.
- Calls only the public endpoints `GET /api/public/assistants/{token}` (organization name) and
  `POST /api/ask/stream` (falling back to `POST /api/ask`), and sends the last few questions and
  answers so follow-up questions make sense. No cookies are sent, and the backend allows these
  routes from any origin.
- Until the first words arrive, a "preparing" bubble shows typing dots, a status line and
  placeholder lines. Animations stop when the visitor prefers reduced motion.
- Keyboard accessible: Enter sends, Shift+Enter adds a new line, Escape closes the panel.

## Demo

`demo-restaurant-page.html` (a fictional "Vicky's Restro" restaurant, used in the demo video) and
`demo-external-page.html` (a fictional "Acme University") are homepages standing in for a customer
site. Paste your snippet at the bottom (replacing the placeholder token) and open the file
directly in a browser, or serve the folder with any static server, e.g.
`python3 -m http.server 5500 --directory embed-widget`.
