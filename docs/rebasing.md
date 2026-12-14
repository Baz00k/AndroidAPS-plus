# Rebasing onto an upstream release

`main` is an upstream release tag plus one squashed commit per merged pull request. A rebase moves that stack onto a
newer tag.

1. **Find both bases.** Fetch `upstream` with its tags. The new base is the tag the maintainer named, otherwise
   upstream's latest release. The old base is `git describe --tags --abbrev=0 main`. Done when both resolve locally.
2. **Rebase on a branch.** From `main`, create `rebase/<new-tag>` and run `git rebase --onto <new-tag> <old-tag>`.
   Resolve each conflict so the AAPS+ change survives with the smallest upstream edit, re-applying wiring and seams
   against upstream's new code. Drop a stack commit only when the new release contains its change. Done when
   `git range-diff <old-tag>..main <new-tag>..HEAD` shows every stack commit either kept with its intent or dropped
   for that reason.
3. **Keep upstream's agent setup out.** AAPS+ replaces upstream's `CLAUDE.md` and `.claude/` with `AGENTS.md` and
   `docs/`. Resolve their modify/delete conflicts as deletions, and delete what upstream added there since the old
   tag, in the stack commit that removed the rest. Done when `git ls-files CLAUDE.md .claude` prints nothing.
4. **Check the documents against the new tree.** `AGENTS.md` and `docs/` name upstream paths, Gradle tasks and
   symbols. Done when each one still exists, or its document is corrected in the stack commit that owns it.
5. **Run CI on the branch.** Push it and run `gh workflow run "AAPS+ CI" --ref rebase/<new-tag>`. Fix a failure in the
   stack commit that caused it. Done when the run is green.
6. **Replace `main`.** The `main` ruleset blocks force-pushes: ask the maintainer to switch it off, run
   `git push --force-with-lease origin rebase/<new-tag>:main`, and ask them to switch it back on. Done when
   `origin/main` is the rebased head, the ruleset is active and the branch is deleted.
7. **Disable upstream's new workflows.** Only AAPS+'s own workflows run in this repository. Done when
   `gh workflow list --all` shows `AAPS+ CI` as the only active one.
