---
name: full-test
description: Tests the whole of Nightjar end to end - all backend tests with coverage, then the real system (app, checker, Kafka, PostgreSQL, mail) started from this checkout and walked through in a real browser from registration to an outage, its alerts, recovery and deletion, with a screenshot of every stage. Use it whenever the user asks to test the application fully, check that everything works, test the frontend or the UI, run end-to-end, e2e, regression or acceptance tests, click through the app, or verify it before a release, merge or pull request, even if they only say "check that nothing is broken". Not for running one test class or for writing unit tests.
---

# Full test of Nightjar

Three layers, because each misses what the next one catches:

| Layer | Proves | Misses |
| --- | --- | --- |
| `./mvnw clean verify` | logic, SQL, security rules, module boundaries | startup, scheduling, Kafka wiring: tests never start the real application |
| `e2e.sh walk` | the running system and the pages' JavaScript, in the order a user meets them | anything it has no stage for |
| Your own eyes on the screenshots, and your own clicks on what changed | layout, wording, new features | - |

The result is a report the user can act on. Find and explain problems; fix them only if
the user asked for that.

`e2e.sh` below is `.claude/skills/full-test/scripts/e2e.sh`.

## 1. Know what is being tested

Look at `git status`, the branch and `git diff main...HEAD --stat`: the report names the
commit and says if there were uncommitted changes, and step 4 needs to know what is new.

If something else is working in this checkout (files change while you look, another
Maven runs), test a `git worktree` of the commit instead: `clean` would delete its
classes, and half-written code would fail for reasons that mean nothing. A worktree has
no uncommitted changes, so say that they were left out.

Requirements: JDK 25, Docker, Node.js. If Docker is not running, ask the user to start
it: nearly everything here needs it.

## 2. Backend

```sh
./mvnw -B -ntp clean verify > "$log" 2>&1
```

Run it in the background with the log in the scratchpad; it takes minutes. `clean`
matters, as stale classes of deleted tests would run too. On failure read
`*/target/surefire-reports/*.txt` for the causes, not just the end of the log. Maven
stops at the first failing module: add `-fae` to see what the others say.

For the report take the number of tests from the `Tests run:` line of each module, and
the coverage from `coverage/target/site/jacoco-aggregate/jacoco.csv`.

A red backend does not end the test. Go on if the application still builds: the user
asked for the whole picture.

## 3. The running system, in a browser

Wait for Maven to finish first: both at once run short of memory, and tests then fail
for no reason of their own.

```sh
e2e.sh up                  # builds the images, starts the stand, waits until it is ready
e2e.sh walk --out "$dir"   # about 3 minutes, most of it waiting for real checks
e2e.sh logs                # what the servers complained about meanwhile
```

The stand is a compose project of its own (`nightjar-e2e`, ports 18080, 18025 and 19000), so a
development instance and its data are left alone. It includes a site that the walk breaks
and repairs, which is how it gets a real outage, and Mailpit, which catches the emails.

The walk ends with a summary and exits with 1 if a stage failed or a page reported a
script error, a CSP violation or a 5xx. `report.md` in `$dir` has the details.

Warnings in the logs are findings too, unless the walk provoked them.

## 4. Look, and cover what is new

Passing assertions say nothing about looks. Open the screenshots, at least those of the
main pages, of the outage and the `phone-*.png` ones, and look for cut-off or
overlapping text, missing styles, raw UTC timestamps, empty places where data belongs,
and wording that does not fit the state.

Then compare the changes from step 1 with the stages in `scripts/walk.mjs`. For every
change that users can see and no stage covers, add a stage where a user would meet it,
with its happy path and one way it is refused, and run the walk again. The stand can stay
up meanwhile: each run registers its own account. Rebuild with `e2e.sh up` after
changing the application. Keep useful stages in `walk.mjs` so that the next run has them,
and tell the user that you changed it.

## 5. Judge each failure

Reproduce it before reporting: run the walk again, or the one test class. Then decide
which it is, as the user needs to act differently on each:

- **A bug in the application.** Find the cause in the code and give `file:line`.
- **An outdated walk**: the page was changed on purpose, and the stage looks for the old
  text. Update the stage to the new behaviour. Never loosen or delete a check merely to
  make it pass: that hides the bug this exists to find.
- **The environment**: no network for a download (run `e2e.sh up` again, finished steps
  are cached), Docker stopped, a port taken.

A failure that comes and goes is a finding of its own; say how often it happened.

## 6. Clean up and report

`e2e.sh down` stops the stand and deletes its data. Leave it up only if the user wants to
look around, and then say so, with the address. Remove a worktree you made, once any
changes to the walk are safe in a branch.

Report in the user's language, the verdict first:

```markdown
**Verdict:** can it be released, and if not, what stands in the way
**Tested:** branch, commit, uncommitted changes or not

| Layer | Result |
| --- | --- |
| Backend | N tests, N failed; line coverage N% |
| Browser | N of N stages; N page problems |
| Server logs | clean, or what was there |

**Problems**, the worst first: what happens, how to reproduce it, the cause (`file:line`), a screenshot's path
**Not tested:** what was left out and why
```

Say what was not tested even when all is green. The walk does not cover Telegram (it needs
a real bot), certificate warnings (the target has no TLS), several application instances,
and upgrades from an older schema with data in it.
