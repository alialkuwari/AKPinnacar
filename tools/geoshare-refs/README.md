# GeoShare reference material (not shipped)

This directory holds **reference** copies of URI-input / Plus Code tests and snippets
from [GeoShare](https://github.com/ooxi/geoshare) (and related packages under
`page.ooooo.geoshare.*`) for behavior comparison while building PinRouter’s
`Parser` / `LinkExpander`.

## License

Upstream GeoShare is **GPL-3.0**. Treat every file here as GPL-licensed
reference material. **Do not copy this code into `:app`, `:send`, `:crypto`, or
`sender/`.** PinRouter product code must remain independently written
(behavior inspiration only — see root `prompt.md`).

## Build status

**Not part of any Gradle module.** These files are not compiled, tested, or
packaged into APKs. Orphan `*Test.kt` sources will not run under
`./gradlew :app:test` and may not compile without the full GeoShare tree.

## Keeping or removing

- Keep for lab comparison, or
- Delete this tree and link to an upstream commit/hash instead if you want a
  cleaner licensing surface in the repo.
