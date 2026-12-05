# Rust migration plan: echo-youtube-extension-old (Kotlin)

3 packages, 61 source files (10739 lines), 15 test files, 0 UI files, grouped into 13 units.

| Ready | Caution | Blocked | Keep in source language |
| ---: | ---: | ---: | ---: |
| 7 | 3 | 3 | 0 |

> 1 file had parse errors; their units are marked caution.

## Start here

No unit is a safe first port yet. See the blocked units and dependencies below.

## Order by package

Packages come after the workspace packages they use. Inside a package, port by wave: a unit's imports are in earlier waves.

### 1. echo-youtube-extension-old (`.`, portable, 0 test files)

| Wave | Unit | Status | Lines | Readiness | Bridge | Main risks |
| ---: | --- | --- | ---: | ---: | --- | --- |
| 0 | `dev/brahmkshatriya/echo/common/models/` | ready | 126 | 75 | JNI | Null references (9); Class inheritance (6) |

### 2. app (`app`, portable, 0 test files)

| Wave | Unit | Status | Lines | Readiness | Bridge | Main risks |
| ---: | --- | --- | ---: | ---: | --- | --- |
| 0 | `app/src/main/java/dev/brahmkshatriya/echo/link/` | blocked | 37 | 47 | JNI | Class inheritance (1); Null references (1) |

### 3. ext (`ext`, portable, 15 test files)

| Wave | Unit | Status | Lines | Readiness | Bridge | Main risks |
| ---: | --- | --- | ---: | ---: | --- | --- |
| 1 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/utils/` | blocked | 286 | 22 | JNI | String offsets and slicing (16); Hash iteration order (1) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/providers/playlists/` | ready | 101 | 87 | JNI | Callback-shaped APIs (3); Null references (3) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/providers/` | ready | 159 | 82 | JNI | Concurrency (5); Callback-shaped APIs (2) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/search/` | ready | 118 | 78 | JNI | Dynamic typing (4); Callback-shaped APIs (2) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/providers/feeds/` | ready | 282 | 74 | JNI | Callback-shaped APIs (11); Null references (3) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/providers/social/` | ready | 146 | 67 | JNI | Hash iteration order (1); Dynamic typing (8) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/auth/` | ready | 173 | 65 | JNI | Null references (11); Concurrency (7) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/providers/playback/` | caution | 627 | 30 | JNI | String offsets and slicing (2); Null references (30) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/` | caution | 1658 | 0 | JNI | String offsets and slicing (4); Callback-shaped APIs (43) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/endpoints/` | caution | 4094 | 0 | JNI | String offsets and slicing (10); Null references (590) |
| 2 | `ext/src/main/java/dev/brahmkshatriya/echo/extension/streaming/` | blocked | 2932 | 0 | JNI | String offsets and slicing (7); Hash iteration order (5) |

## Maven dependencies

| Package | Units | Rust | Fit | Note |
| --- | ---: | --- | --- | --- |
| `android.content` | 2 | - | none | The Android framework is the platform the port runs under, not a library it replaces. |
| `android.os` | 2 | - | none | The Android framework is the platform the port runs under, not a library it replaces. |
| `android.webkit` | 2 | - | none | The Android framework is the platform the port runs under, not a library it replaces. |
| `android.annotation` | 1 | - | none | The Android framework is the platform the port runs under, not a library it replaces. |
| `android.app` | 1 | - | none | The Android framework is the platform the port runs under, not a library it replaces. |
| `android.net` | 1 | - | none | The Android framework is the platform the port runs under, not a library it replaces. |
| `android.util` | 1 | - | none | The Android framework is the platform the port runs under, not a library it replaces. |
| `dev.brahmkshatriya` | 10 | ? | unknown |  |
| `dev.toastbits` | 10 | ? | unknown |  |
| `okhttp3.RequestBody` | 3 | ? | unknown |  |
| `okhttp3.ConnectionPool` | 2 | ? | unknown |  |
| `okhttp3.MediaType` | 2 | ? | unknown |  |
| `okhttp3.OkHttpClient` | 2 | ? | unknown |  |
| `okhttp3.Request` | 2 | ? | unknown |  |
| `okhttp3.HttpUrl` | 1 | ? | unknown |  |
| `org.mozilla` | 1 | ? | unknown |  |
| `org.schabi` | 1 | ? | unknown |  |
| `kotlinx.coroutines` | 8 | tokio, rayon | partial | suspend functions stay in Kotlin in phase 1 |
| `io.ktor` | 5 | axum, reqwest | partial |  |
| `kotlinx.serialization` | 7 | serde, serde_json | good | Kotlinx serialization maps to serde |

## Blocked

- `app/src/main/java/dev/brahmkshatriya/echo/link/`: `android.app` has no Rust equivalent.
- `ext/src/main/java/dev/brahmkshatriya/echo/extension/streaming/`: `android.annotation` has no Rust equivalent.
- `ext/src/main/java/dev/brahmkshatriya/echo/extension/utils/`: `android.webkit` has no Rust equivalent.

## Risk guide

- **String offsets and slicing** (High): Rust slices strings at UTF-8 byte offsets that fall on character boundaries. Convert offsets from the source's indexing units as needed and test with non-ASCII text.
- **Regex features the `regex` crate lacks** (High): Lookaround, backreferences and the `y` flag are not in the `regex` crate. Use `fancy-regex` for those patterns, or rewrite them, and test them on non-ASCII text: `\w`, `\b` and case-insensitive matching differ between engines even where a pattern compiles. JS `/i` without `u` never matches a non-ASCII letter to an ASCII one, Rust `(?i)` does (`ſ` matches `s`, the Kelvin sign `K` matches `k`): write `(?i-u)` or compare with `eq_ignore_ascii_case`.
- **Dynamic typing** (Medium): Values whose shape is checked at runtime need an explicit Rust enum or `serde_json::Value`.
- **Exceptions** (Low): Represent source exceptions with `Result`. Preserve the original exception type and message when errors cross the bridge.
- **Class inheritance** (Medium): Class hierarchies become traits plus composition; `instanceof` checks become enums.
- **Reflection and prototypes** (Medium): Proxy, Reflect, Symbol and prototype tricks need a redesign, not a translation.
- **Callback-shaped APIs** (Medium): Function-typed parameters and methods cross the bridge on every call. Keep boundaries coarse: pass data in, get data out.
- **Integer width and overflow** (Medium): Python ints never overflow; C, Go and Java ints wrap or are undefined on overflow. Pick i64, i128 or a bignum crate deliberately, and use wrapping_* where the source wraps.
- **Division and modulo** (Medium): Python `//` and `%` floor toward negative infinity (the remainder takes the sign of the divisor); Rust `/` and `%` truncate. `div_euclid` and `rem_euclid` equal the floor forms only for a positive divisor (`7.div_euclid(-2)` is -3, Python's `7 // -2` is -4): write `q = a / b; if a % b != 0 && (a < 0) != (b < 0) { q - 1 }` and `r = a % b; if r != 0 && (r < 0) != (b < 0) { r + b }`, and record negative divisors. C division by zero is undefined.
- **Hash iteration order** (High): Set and map iteration order comes from the source language's hash function. A port cannot reproduce it: sort before output, or make the order part of the contract.
- **Concurrency** (Medium): Threads, goroutines and locks need a design in Rust (channels, Send/Sync), not a line-by-line translation; keep concurrency in the caller where possible.
- **Null references** (Medium): Any reference may be null in the source: decide per parameter whether it is `Option` and what null means, instead of mapping every value to `Option`.
- **Clock and random numbers** (Low): Results that depend on the time or on random numbers differ on every run, so a plain recording cannot pin them down. Record with `record --pin-clock` (TS/JS with the napi bridge, Python): `Date.now()`, `new Date()` and `Math.random` (`time.time`, `datetime.now` and `random`) then return fixed values during record, diff and gate, and the port reads the same ones from `src/port/pinned.rs` (`now_ms()`, `random()`, a documented mulberry32). Or pass the time and the seed in as parameters.
- **State outside the arguments (globals, environment)** (Medium): A function that reads or changes a module, package or global variable, or reads the environment, does not depend on its arguments alone: a port owns a second copy of the variable (other code of the source module no longer sees its changes) and a recording holds this machine's value. `bridge` keeps such an export in the source language; port it together with the state, or pass the state in as a parameter.
- **Global and app state** (Medium): The result depends on state the running app owns: a singleton reached through a static accessor (`LocaleManager.instance()`, `getInstance()`) or a static field that changes. A port has no such state to read, so `bridge` keeps a function that reads it, directly or through the unit's other functions, in the original. Port the pure part with that state as parameters (the locale, the visitor id) and leave the read in the caller.
