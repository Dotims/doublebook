# 0014: the light switch changed no colour

- Date: 2026-12-26
- Where: `web`, the style sheet and `theme.ts`
- Effect: The page takes its theme from the system, and a button in the header switches it. Since 2026-12-23 that button had changed its own label and remembered the choice, while every colour stayed as it was. A visitor with a dark system could not get the light page, or the other way round. Sales, races and verdicts were not touched.

## How it was found

The bar of a phone's browser was to take the colour of the chosen theme. The test for that change clicks the button and reads the colour of the bar. With the change in place it was still red, because the page under the bar had not changed either:

```
Expected: "rgb(27, 14, 24)"
Received: "rgb(243, 164, 139)"
```

## Cause

Every colour is written as `light-dark(a, b)`, and the button set `color-scheme` on the root element from the script. The build aims at browsers that are slightly too old for `light-dark()`, so it replaces it by a pair of helper variables. The style sheet sets those next to each `color-scheme` that it contains, and it knows nothing about one that a script has set.

The development server rewrites nothing, so there the button worked. The tests of both themes run on the built page, but they ask the browser for a dark system, and that way worked too. No test had pressed the button and looked at a colour.

## Fix

The script writes the choice into `data-theme`, and the style sheet turns it into `color-scheme`. The build sees both rules and rewrites them together with the colours. Browsers without `light-dark()` get a working switch as well.

## Regression test

`page.spec.ts`, "the house lights stay as the visitor left them": after a click, and again after a reload, the floor and the bar of the browser have the colour of the other theme. It failed on the old build in both directions.
