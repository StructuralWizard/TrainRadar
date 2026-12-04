# The instrumented smoke test (androidTest) against a shrunk debug build
# (CI: -Pshrink=true): its libraries aren't shrunk, only checked against
# the app's.
-dontwarn **
-dontobfuscate
