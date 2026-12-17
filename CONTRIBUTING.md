# Contributing to agdroid

## Before you start

If this is your first pull request, open a [Discussion](https://github.com/airobot/agdroid/discussions) that says
what you plan to build and why, and wait for a reply before writing code. Finding out early that an idea does not fit
costs less than finding out after a finished PR.

agdroid follows agterm's iPhone app. A feature the iPhone app does not have needs a reason that comes from Android
itself, and an agterm feature belongs in [agterm](https://github.com/umputun/agterm), not in a workaround here.
Discussions are for ideas and questions. Issues are for concrete bugs and for features already agreed in a Discussion.

## Is it worth it?

- **Does it help most users, or one setup?** A feature for a handful of edge cases rarely pays for its upkeep.
- **Does it belong in agterm?** The phone speaks agterm's protocol and never invents its own. If the Mac side lacks
  something, ask there first.
- **Is the code proportional to the value?** Keep it small.

## Development setup

You need Android Studio (or the Android SDK with platform 37) and Java 21, which Robolectric needs for the JVM tests.
If Gradle does not find Java 21, set `org.gradle.java.installations.paths` in `~/.gradle/gradle.properties`.

| command | what it does |
|---|---|
| `./gradlew :app:assembleDebug` | debug APK |
| `./gradlew :app:testDebugUnitTest` | the JVM tests: unit, integration against a fake ssh Mac, Robolectric UI |
| `scripts/install-hooks.sh` | runs the JVM tests before every commit |
| `scripts/e2e.sh` | end-to-end tests on a device against a real Mac running agterm; not part of CI |

The JVM tests must be green before you send a PR. CI runs the same tests and builds the APK.

## AI-assisted contributions

AI help is welcome, with the same expectations agterm has:

- Review your own code before submitting it, whoever wrote it.
- Follow the project's conventions (see [CLAUDE.md](CLAUDE.md)); read the code first.
- You must understand and be able to explain every line you submit. "The AI wrote it" is not an answer in review.
- Commit messages and PR descriptions say something specific.
- Keep PRs focused and sized for a person to review. Split large changes.

Unreviewed AI output, failing tests, and tests that check nothing a user would notice breaking will not be accepted.

## Issues and PRs

Every issue and pull request answers two questions:

1. **What is the problem?** What exactly is broken, missing or awkward.
2. **How does this solve it?** Why this approach, and how it fixes the cause rather than the symptom.

A PR with no problem statement will be closed.
