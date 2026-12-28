# TODO

## PMD cleanup (non-blocking)

`./gradlew install` and `./gradlew build` succeed; PMD currently reports violations without
failing the build. Clean these up in a follow-up pass, prioritizing correctness issues over
class-size/test-style noise.

- [ ] Reduce main-source PMD violations (179 at last run):
  - `AvoidCatchingGenericException` (39)
  - `NullAssignment` (25)
  - `CognitiveComplexity` (14)
  - `GuardLogStatement` (13)
  - `CloseResource` (11 — verify false positives where resources are closed in `stop()`/`close()`)
  - `NonSerializableClass` (11 — Swing classes; add `serialVersionUID` or suppress)
  - `AvoidDuplicateLiterals` (10)
  - `AvoidLiteralsInIfCondition` (9)
  - `ReturnEmptyCollectionRatherThanNull` (8)
  - `AvoidFieldNameMatchingMethodName` (6)
  - `GodClass` (5)
  - Remaining smaller rules: loop allocations, exception-as-flow-control, coupling, unused
    assignment, deeply nested ifs, API clarity, literal comparisons, assignment in operand,
    inefficient empty-string check, classloader, hard-coded IP fixture, try-with-resources, loop
    reassignment, empty catch, unused parameter.
- [ ] Prioritize real issues first: `UnusedAssignment`, `EmptyCatchBlock`, `ExceptionAsFlowControl`,
  `UnusedFormalParameter`, and any genuine resource leak or logic warning.
- [ ] Reduce test-source PMD violations (55 at last run): mostly
  `UnitTestContainsTooManyAsserts`, duplicate literals, try-with-resources, and test-style rules.

## Remaining feature/hardening work

- [ ] Streamed sidecar events instead of UI polling
- [ ] Attachment upload progress and cancel
- [ ] Legacy Matrix SSO fallback (native MAS OAuth is implemented)
- [ ] Protocol JSON schemas and golden fixtures
- [ ] Clean-VM release tests on Linux and Windows
- [ ] Live user testing: Settings/OD gating, OAuth login, room join/DM/invite, notifications,
  attachment Open; OD map interoperability testing waits for OD colleagues.
