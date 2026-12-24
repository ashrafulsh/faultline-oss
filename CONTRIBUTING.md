# Contributing

1. Branch from `dev`. Pull requests go to `dev`; nobody pushes to it directly.
2. Write the test first and see it fail.
3. Run `scripts/check.sh` before you push. CI runs the same groups; `local_checks` runs what you keep in `.local/checks` and does nothing without it.
4. One subject per pull request, small enough to read in one sitting.

## What the build refuses

- A `domain` package that uses anything but the JDK.
- One service that uses the code of another.
- Time that does not come from the injected `Clock`.
- Comments in Java, SQL, YAML, TypeScript, shell and Python. Put the intent into names, types and tests.
- Ant Design, an icon or a chart imported outside `web/src/ui`, and a colour or text size outside the theme file. How pages are built: [design](docs/design.md).
- An `await` in a loop, and a page or frame that is heavier than its limit.
- An action without a commit SHA, an image without a digest, a published port outside 21100 to 21199 or not on `127.0.0.1`.
- A document or picture that git ignores.
- Less than 80% of the lines of a module covered by its tests.

Java is formatted by google-java-format: `./mvnw spotless:apply`. A database change is a new Flyway file; a merged file is never edited.
