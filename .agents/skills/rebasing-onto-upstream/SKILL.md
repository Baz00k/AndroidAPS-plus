---
name: rebasing-onto-upstream
description: Rebase AAPS+ `main` onto a new upstream AndroidAPS release.
disable-model-invocation: true
---

# Rebasing onto upstream

`main` is an upstream release tag plus one squashed commit per merged AAPS+ pull request.

1. Fetch `upstream` with tags. The new base is the tag the maintainer named, otherwise upstream's latest release; the
   old base is the tag `main` sits on. Done when both resolve locally.
2. Run `git rebase --onto <new-tag> <old-tag> main`. Resolve each conflict so the AAPS+ change survives with the least
   upstream edit, re-applying wiring and seams against upstream's new code. Done when the rebase completes and every
   stack commit still does what its pull request said.
3. Keep upstream's agent setup out: AAPS+ replaces `CLAUDE.md` and `.claude/` with `AGENTS.md` and `.agents/skills/`.
   Resolve their modify/delete conflicts as deletions, and delete what upstream added there since the old tag, in the
   stack commit that removed the rest. Done when `git ls-tree -r --name-only HEAD -- CLAUDE.md .claude` lists only the
   `.claude/skills/` links into `.agents/skills/`.
4. Run the unit suite on the rebased branch. Fix a failure in the stack commit that caused it.
5. The `main` ruleset blocks force-pushes: ask the maintainer to switch it off, force-push `main`, then ask them to
   switch it back on.
6. Disable every workflow upstream added since the old tag; only AAPS+'s own workflows run here. Done when
   `gh workflow list --all` shows only `AAPS+ CI` active and its run on `main` is green.
