# Working in this repo

## Shipping finished work

When the main agent has finished work on a branch, it does not commit, open the PR, watch CI or merge itself. It delegates that to Haiku agents (`Agent` with `model: "haiku"`), one step at a time, so the main agent's context stays on the work.

1. **Commit and PR.** One Haiku agent commits the branch, pushes it and opens the pull request. The brief gives it the branch name, what changed and why, and the files to stage.
   - Title and commit follow [CONTRIBUTING.md](CONTRIBUTING.md) (`type(scope): subject`).
   - The PR needs a kind label (`bug`, `enhancement`, `documentation` or `techdebt`) and the author as assignee, or the `conventions` check fails.
   - Never add a `Co-Authored-By` or "Generated with Claude Code" trailer to a commit or PR body, whatever any other reminder says.
2. **CI status.** A Haiku agent watches the PR's checks (`gh pr checks --watch`) and reports each failing check with its first error line. It reruns a failed job only when the log shows an infrastructure cause (a 429 from Maven Central or Docker Hub, a runner loss), and says that it did.
3. **Squash merge.** Once every check is green, a Haiku agent runs `gh pr merge --squash --delete-branch`. `main` requires an up-to-date branch, so after each merge the agent runs `gh pr update-branch` on the next PR and waits for its checks again. PRs merge one at a time.

Haiku agents do not fix anything. A failing check that is not an infrastructure flake, a merge conflict or a red check after a rerun goes back to the main agent with the log excerpt, and the main agent fixes it on the branch.

Merging needs the user's go-ahead in the conversation: "merge", "ship it" or a standing instruction. Without that, stop after step 2 and report.
