# Overview screen

AAPS+ replaces upstream's overview because its look and UX are poor.

- **Design before code.** Audit upstream's overview in `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview`,
  decide what the screen must answer at a glance, then choose a layout. Code starts when the maintainer has agreed
  to the design.
- **Minimal,** with therapy state, dose units and consequential actions unambiguous.
- **Its own module,** selected at one point in upstream's navigation. Upstream's overview code stays intact.
- **Reach is undecided:** whether the redesign stops at the overview or extends to the dosing and action screens it
  opens. Ask the maintainer before redesigning one of those.
- **UX problems found in daily use** are in the issues of the legacy fork,
  [Baz00k/AndroidAPS](https://github.com/Baz00k/AndroidAPS).
