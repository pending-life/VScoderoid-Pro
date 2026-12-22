# VScoderoid inventory audit

Decisions: KEEP / ADD / MERGE / REMOVE / UNSUPPORTED. **Honest scope: catalogue, install routes and logic were audited and tested on a development machine (mock apt, no network). Nothing here is verified on the phone. "Offered only if this device lists it" means the Install button appears only when this Debian 13 arm64 really has the package (checked live); a package that is not there shows under "Not available" instead of being faked.**

## A. Languages report

### A. Native compilers and toolchains

| Inventory item | Catalogue entry | Genuine software / route | Decision | Shared / notes |
|---|---|---|---|---|
| GCC | GCC Toolchain (`gcc`) | Debian package gcc/g++/libc6-dev (offered only if this device lists it) | **KEEP** | - |
| LLVM / Clang | Clang / LLVM (`clang`) | Debian package clang/libc6-dev (offered only if this device lists it) | **KEEP** | - |
| MSVC | MSVC (`msvc`) | not available: Windows-only (Visual Studio). Use GCC or Clang here. | **UNSUPPORTED** | - |
| Rustc + Cargo | Rust (`rust`) | Debian package rustc/cargo (offered only if this device lists it) | **KEEP** | - |
| Go | Go (`go`) | Debian package golang-go (offered only if this device lists it) | **KEEP** | - |
| Zig | Zig (`zig`) | Debian package zig (offered only if this device lists it) | **KEEP** | - |
| GNU COBOL | COBOL (`cobol`) | Debian package gnucobol4 (offered only if this device lists it) | **KEEP** | - |
| GHC | Haskell (`haskell`) | Debian package ghc (offered only if this device lists it) | **KEEP** | - |
| Swift | Swift (`swift`) | Debian package swiftlang (offered only if this device lists it); No verified install route for Debian 13 arm64 yet: not in the Debian archive on this device, and swift.org toolchains are not verified for this system. | **UNSUPPORTED** | - |
| Nim | Nim (`nim`) | Debian package nim (offered only if this device lists it) | **KEEP** | - |
| DMD / LDC | D (`dlang`) | Debian package ldc (offered only if this device lists it) | **KEEP** | DMD is x86-only; LDC covers D |
| GNAT | Ada (`ada`) | Debian package gnat (offered only if this device lists it) | **KEEP** | - |
| Free Pascal | Pascal (`pascal`) | Debian package fpc (offered only if this device lists it) | **KEEP** | - |
| Delphi | Delphi (`delphi`) | not available: Proprietary and Windows-hosted; Free Pascal covers Object Pascal here. | **UNSUPPORTED** | - |
| Vala | Vala (`vala`) | Debian package valac (offered only if this device lists it) | **ADD** | - |
| Crystal | Crystal (`crystal`) | Debian package crystal (offered only if this device lists it) | **ADD** | - |
| OCaml | OCaml (`ocaml`) | Debian package ocaml (offered only if this device lists it) | **KEEP** | - |
| Kotlin | Kotlin (`kotlin`) | official arm64 release (kotlin), checksum verified | **KEEP** | needs Java |
| Scala | Scala (`scala`) | Debian package scala (offered only if this device lists it) | **KEEP** | needs Java |
| TypeScript (tsc) | TypeScript (`typescript`) | npm package on Node.js | **KEEP** | needs Node.js |
| CoffeeScript | CoffeeScript (`coffeescript`) | npm package on Node.js | **ADD** | needs Node.js |
| V | V (`vlang`) | not available: Not in Debian; the project publishes no checksum for its arm64 build, so no verified install route. | **UNSUPPORTED** | - |
| Odin | Odin (`odin`) | not available: Not in Debian; only nightly archives without published checksums, so no verified install route. | **UNSUPPORTED** | - |
| Mojo | Mojo (`mojo`) | not available: Proprietary Modular toolchain; not verified for Debian ARM64 + PRoot. | **UNSUPPORTED** | - |
| Gleam | Gleam (`gleam`) | Debian package gleam (offered only if this device lists it) | **ADD** | - |
| Ballerina | Ballerina (`ballerina`) | not available: Not in Debian; no verified checksummed ARM64 package route yet. | **UNSUPPORTED** | - |
| Haxe | Haxe (`haxe`) | Debian package haxe (offered only if this device lists it) | **ADD** | - |
| Elm | Elm (`elm`) | not available: The official Elm binary has no Linux ARM64 build. | **UNSUPPORTED** | - |
| PureScript | PureScript (`purescript`) | not available: No verified Linux ARM64 route (npm wrapper downloads x86-64). | **UNSUPPORTED** | - |
| ReScript | ReScript (`rescript`) | npm package on Node.js | **ADD** | needs Node.js |
| Idris 2 | Idris 2 (`idris2`) | Debian package idris2 (offered only if this device lists it) | **ADD** | - |
| Agda | Agda (`agda`) | Debian package agda (offered only if this device lists it) | **ADD** | - |
| Roc | Roc (`roc`) | not available: Nightly builds only, no verified ARM64 route. | **UNSUPPORTED** | - |
| Carbon | Carbon (`carbon`) | not available: Experimental, no release toolchain exists. | **UNSUPPORTED** | - |
| Jai | Jai (`jai`) | not available: Closed beta, not publicly distributable. | **UNSUPPORTED** | - |
| Hare | Hare (`hare`) | Debian package hare (offered only if this device lists it) | **ADD** | - |
| Chapel | Chapel (`chapel`) | not available: Not in Debian; no verified ARM64 package route yet. | **UNSUPPORTED** | - |
| EiffelStudio | Eiffel (EiffelStudio) (`eiffel`) | not available: No Linux ARM64 build is published. | **UNSUPPORTED** | - |
| GNU Modula-2 | Modula-2 (`modula2`) | Debian package gm2 (offered only if this device lists it) | **ADD** | shares the GCC toolchain |
| Gforth | Forth (`gforth`) | Debian package gforth (offered only if this device lists it) | **ADD** | - |

### B. JVM and .NET

| Inventory item | Catalogue entry | Genuine software / route | Decision | Shared / notes |
|---|---|---|---|---|
| OpenJDK | Java (`java`) | Debian package default-jdk-headless (offered only if this device lists it) | **KEEP** | - |
| Groovy | Groovy (`groovy`) | Debian package groovy (offered only if this device lists it) | **KEEP** | needs Java |
| Clojure | Clojure (`clojure`) | Debian package clojure (offered only if this device lists it) | **KEEP** | needs Java |
| .NET SDK (C#) | C# (`csharp`) | official arm64 release (dotnet), checksum verified | **KEEP** | F# and VB.NET are cards on this same install |
| Mono | Mono (`mono`) | Debian package mono-complete (offered only if this device lists it) | **ADD** | optional alternative |
| GraalVM | GraalVM (`graalvm`) | not available: Official ARM64 archives exist but the installer is not implemented/verified yet; OpenJDK covers the JVM languages. | **UNSUPPORTED** | optional alternative |

### C. Interpreters and runtimes

| Inventory item | Catalogue entry | Genuine software / route | Decision | Shared / notes |
|---|---|---|---|---|
| CPython | Python (`python`) | Debian package python3/python3-pip/python3-venv (offered only if this device lists it) | **KEEP** | - |
| PyPy | PyPy (`pypy`) | Debian package pypy3 (offered only if this device lists it) | **ADD** | optional |
| Ruby | Ruby (`ruby`) | Debian package ruby (offered only if this device lists it) | **KEEP** | - |
| Perl | Perl (`perl`) | Debian package perl (offered only if this device lists it) | **KEEP** | - |
| Rakudo + MoarVM | Raku (`raku`) | Debian package rakudo (offered only if this device lists it) | **ADD** | - |
| Lua | Lua (`lua`) | Debian package lua5.4 (offered only if this device lists it) | **KEEP** | - |
| LuaJIT | LuaJIT (`luajit`) | Debian package luajit (offered only if this device lists it) | **ADD** | optional |
| PHP | PHP (`php`) | Debian package php-cli (offered only if this device lists it) | **KEEP** | - |
| HHVM | HHVM (`hhvm`) | not available: No supported Debian 13 ARM64 packages; PHP covers PHP here. | **UNSUPPORTED** | - |
| GNU R | R (`r`) | Debian package r-base-core (offered only if this device lists it) | **KEEP** | - |
| Julia | Julia (`julia`) | official arm64 release (julia), checksum verified | **KEEP** | - |
| Bash | Bash (`bash`) | Debian package bash (offered only if this device lists it) | **KEEP** | base system, detected not installed |
| Zsh | Zsh (`zsh`) | Debian package zsh (offered only if this device lists it) | **ADD** | - |
| Fish | Fish (`fish`) | Debian package fish (offered only if this device lists it) | **ADD** | - |
| PowerShell | PowerShell (`powershell`) | official arm64 release (powershell), checksum verified | **KEEP** | - |
| CMD | CMD (`cmd`) | not available: Windows-only. | **UNSUPPORTED** | - |
| Tcl | Tcl (`tcl`) | Debian package tcl (offered only if this device lists it) | **KEEP** | - |
| GNU Awk | AWK (gawk) (`gawk`) | Debian package gawk (offered only if this device lists it) | **ADD** | - |
| sed | sed (`sed`) | Debian package sed (offered only if this device lists it) | **ADD** | base system |
| Regina REXX | REXX (`rexx`) | Debian package regina-rexx (offered only if this device lists it) | **ADD** | - |
| Racket | Racket (`racket`) | Debian package racket (offered only if this device lists it) | **KEEP** | - |
| GNU Guile | Scheme (`scheme`) | Debian package guile-3.0 (offered only if this device lists it) | **KEEP** | - |
| SBCL | Common Lisp (`lisp`) | Debian package sbcl (offered only if this device lists it) | **KEEP** | - |
| SWI-Prolog | Prolog (`prolog`) | Debian package swi-prolog (offered only if this device lists it) | **KEEP** | - |
| Pharo VM | Pharo (`pharo`) | not available: Official VM is fetched by an unchecked script; not implemented. | **UNSUPPORTED** | - |
| Janet | Janet (`janet`) | Debian package janet (offered only if this device lists it) | **ADD** | - |
| Wren | Wren (`wren`) | not available: No Debian package and no checksummed release. | **UNSUPPORTED** | - |
| Squirrel | Squirrel (`squirrel`) | Debian package squirrel3 (offered only if this device lists it) | **ADD** | - |
| Io | Io (`io`) | not available: No Debian 13 package; project is unmaintained. | **UNSUPPORTED** | - |
| Factor | Factor (`factor`) | not available: Official binaries are x86-64 only. | **UNSUPPORTED** | - |
| Red | Red (`red`) | not available: Official binaries are 32-bit x86 only. | **UNSUPPORTED** | - |
| Salesforce Apex | Salesforce Apex (`apex`) | not available: Runs only inside the Salesforce cloud; there is no local runtime. | **UNSUPPORTED** | - |
| SAP ABAP | SAP ABAP (`abap`) | not available: Runs only on SAP application servers; no local runtime. | **UNSUPPORTED** | - |
| SAS | SAS (`sas`) | not available: Commercial product, no Linux ARM64 build. | **UNSUPPORTED** | - |
| Stata | Stata (`stata`) | not available: Commercial product, no Linux ARM64 build. | **UNSUPPORTED** | - |

### D. JavaScript and WebAssembly

| Inventory item | Catalogue entry | Genuine software / route | Decision | Shared / notes |
|---|---|---|---|---|
| Node.js | Node.js (`nodejs`) | Debian package nodejs/npm (offered only if this device lists it) | **KEEP** | - |
| Deno | Deno (`deno`) | official arm64 release (deno), checksum verified | **KEEP** | alternative, never auto-installed |
| Bun | Bun (`bun`) | official arm64 release (bun), checksum verified | **KEEP** | alternative, never auto-installed |
| Wasmtime | WebAssembly (Wasmtime) (`wasmtime`) | Debian package wasmtime (offered only if this device lists it) | **ADD** | - |

### E. Smart contracts

| Inventory item | Catalogue entry | Genuine software / route | Decision | Shared / notes |
|---|---|---|---|---|
| Solc | Solidity (`solc`) | Debian package solc (offered only if this device lists it) | **ADD** | - |
| Vyper | Vyper (`vyper`) | not available: Python package; needs a pip/pipx install route that is not implemented yet. | **UNSUPPORTED** | - |
| Move | Move (`move`) | not available: No verified checksummed ARM64 release route. | **UNSUPPORTED** | - |
| Cairo | Cairo (`cairo`) | not available: No verified checksummed ARM64 release route yet. | **UNSUPPORTED** | - |
| Clarinet | Clarinet (`clarinet`) | not available: No verified checksummed ARM64 release route yet. | **UNSUPPORTED** | Clarity development environment, not a compiler |

### F. Assembly, graphics, hardware

| Inventory item | Catalogue entry | Genuine software / route | Decision | Shared / notes |
|---|---|---|---|---|
| NASM | Assembly (NASM) (`nasm`) | Debian package nasm (offered only if this device lists it) | **KEEP** | - |
| MASM | MASM (`masm`) | not available: Windows-only. Use NASM or GNU as. | **UNSUPPORTED** | - |
| GNU Assembler | Assembly (GNU as) (`gas`) | Debian package binutils (offered only if this device lists it) | **ADD** | - |
| DirectX Shader Compiler | DirectX Shader Compiler (`dxc`) | not available: Linux binaries are x86-64 only; running them through Box64 is not verified. | **UNSUPPORTED** | - |
| glslang | GLSL (glslang) (`glslang`) | Debian package glslang-tools (offered only if this device lists it) | **ADD** | - |
| GHDL | VHDL (GHDL) (`ghdl`) | Debian package ghdl (offered only if this device lists it) | **ADD** | - |
| Icarus Verilog | Verilog (Icarus) (`iverilog`) | Debian package iverilog (offered only if this device lists it) | **ADD** | - |

### G. Engines and environments

| Inventory item | Catalogue entry | Genuine software / route | Decision | Shared / notes |
|---|---|---|---|---|
| Godot | Godot Engine (`godot`) | Debian package godot3 (offered only if this device lists it) | **ADD** | - |
| AppleScript OSA | AppleScript (`applescript`) | not available: macOS-only. | **UNSUPPORTED** | - |
| AutoHotkey | AutoHotkey (`autohotkey`) | not available: Windows-only. | **UNSUPPORTED** | - |
| GNU Octave | Octave (`octave`) | Debian package octave (offered only if this device lists it) | **KEEP** | - |
| MATLAB | MATLAB (`matlab`) | not available: Proprietary, licence required, no Linux ARM64 build. GNU Octave is the open alternative. | **UNSUPPORTED** | - |

Existing language entries not in your list, kept because they are genuine (nothing was REMOVED): C, C++, Objective-C, F#, Dart, Elixir, Erlang, Fortran. F# was MERGED into the .NET SDK card.

## B. Database report

| Product | Kind | Route | Decision |
|---|---|---|---|
| SQLite | Embedded database | Debian package sqlite3 (offered only if this device lists it) | **KEEP** |
| PostgreSQL | Relational database | Debian package postgresql (offered only if this device lists it) | **KEEP** |
| MySQL | Relational database | Debian package mysql-server (offered only if this device lists it); Debian does not ship MySQL (MariaDB is the compatible replacement). Oracle's own repository is not verified for Debian 13 arm64 yet. | **UNSUPPORTED** |
| MariaDB | Relational database | Debian package mariadb-server (offered only if this device lists it) | **KEEP** |
| Oracle Database | Relational database | not available: Oracle publishes ARM64 database builds only for Oracle Linux; there is no Debian package. | **UNSUPPORTED** |
| SQL Server | Relational database | not available: SQL Server for Linux is published for x86-64 only. | **UNSUPPORTED** |
| MongoDB | Document database | Debian package mongodb-server (offered only if this device lists it); Not in the Debian archive. MongoDB publishes arm64 packages only for specific Debian releases; no verified route for Debian 13 yet. | **UNSUPPORTED** |
| Cassandra | Distributed NoSQL database | Debian package cassandra (offered only if this device lists it); Not in the Debian archive. The Apache repository needs Java 17 and is not verified under PRoot yet. | **UNSUPPORTED** |
| CouchDB | Document database | Debian package couchdb (offered only if this device lists it); Not in the Debian archive. The Apache CouchDB repository has no verified Debian 13 arm64 packages yet. | **UNSUPPORTED** |
| Redis | In-memory data store | Debian package redis-server (offered only if this device lists it) | **KEEP** |
| Valkey | In-memory data store | Debian package valkey-server (offered only if this device lists it) | **KEEP** |
| Memcached | Caching system (not a database) | Debian package memcached (offered only if this device lists it) | **KEEP** |
| Mosquitto | MQTT message broker (not a database) | Debian package mosquitto (offered only if this device lists it) | **KEEP** |

Corrections: each entry carries its real kind (Memcached = caching system, Mosquitto = MQTT broker, both labelled "not a database"); Redis/Valkey and MySQL/MariaDB stay separate products; no duplicate records.

## C. Dev tools report

| Tool | Catalogue entry | Route | Decision | Notes |
|---|---|---|---|---|
| GCC Toolchain | GCC Toolchain (`gcc`) | Debian package gcc/g++/libc6-dev (offered only if this device lists it) | **KEEP** | umbrella card: C, C++, Objective-C, Fortran, Modula-2 use it |
| LLVM / Clang | Clang / LLVM (`clang`) | Debian package clang/libc6-dev (offered only if this device lists it) | **KEEP** | C/C++ can also run on it |
| GDB | GDB (`gdb`) | Debian package gdb (offered only if this device lists it) | **KEEP** | - |
| LLDB | LLDB (`lldb`) | Debian package lldb (offered only if this device lists it) | **ADD** | - |
| Valgrind | Valgrind (`valgrind`) | Debian package valgrind (offered only if this device lists it) | **KEEP** | - |
| GNU Make | Make (`make`) | Debian package make (offered only if this device lists it) | **KEEP** | - |
| CMake | CMake (`cmake`) | Debian package cmake (offered only if this device lists it) | **KEEP** | - |
| Ninja | Ninja (`ninja`) | Debian package ninja-build (offered only if this device lists it) | **KEEP** | - |
| Meson | Meson (`meson`) | Debian package meson (offered only if this device lists it) | **KEEP** | - |
| Bazel | Bazel (`bazel`) | Debian package bazel-bootstrap (offered only if this device lists it) | **ADD** | needs Java |
| npm | npm (`npm`) | Debian package npm (offered only if this device lists it) | **KEEP** | needs Node.js |
| Yarn | Yarn (`yarn`) | npm package on Node.js | **KEEP** | needs Node.js |
| pnpm | pnpm (`pnpm`) | npm package on Node.js | **KEEP** | needs Node.js |
| Composer | Composer (`composer`) | Debian package composer (offered only if this device lists it) | **KEEP** | needs PHP |
| pip | pip (`pip`) | Debian package python3-pip (offered only if this device lists it) | **ADD** | needs Python |
| uv | uv (`uv`) | official arm64 release (uv), checksum verified | **KEEP** | - |
| pipx | pipx (`pipx`) | Debian package pipx (offered only if this device lists it) | **KEEP** | needs Python |
| Maven | Maven (`maven`) | Debian package maven (offered only if this device lists it) | **KEEP** | needs Java |
| Gradle | Gradle (`gradle`) | Debian package gradle (offered only if this device lists it) | **KEEP** | needs Java |
| Cargo | Cargo (`cargo`) | same installation as Rust | **MERGE** | MERGE: alias of Rust, never a second copy |
| Git | Git (`git`) | Debian package git (offered only if this device lists it) | **KEEP** | - |
| GitHub CLI | GitHub CLI (`gh`) | Debian package gh (offered only if this device lists it) | **KEEP** | - |
| curl | curl (`curl`) | Debian package curl (offered only if this device lists it) | **KEEP** | - |
| wget | wget (`wget`) | Debian package wget (offered only if this device lists it) | **KEEP** | - |
| jq | jq (`jq`) | Debian package jq (offered only if this device lists it) | **KEEP** | - |
| ripgrep | ripgrep (`ripgrep`) | Debian package ripgrep (offered only if this device lists it) | **KEEP** | - |
| tmux | tmux (`tmux`) | Debian package tmux (offered only if this device lists it) | **KEEP** | - |
| Vim | Vim (`vim`) | Debian package vim (offered only if this device lists it) | **KEEP** | - |
| nano | nano (`nano`) | Debian package nano (offered only if this device lists it) | **KEEP** | - |
| htop | htop (`htop`) | Debian package htop (offered only if this device lists it) | **KEEP** | - |
| ShellCheck | ShellCheck (`shellcheck`) | Debian package shellcheck (offered only if this device lists it) | **KEEP** | - |
| zip | zip (`zip`) | Debian package zip (offered only if this device lists it) | **KEEP** | split from the old combined entry |
| unzip | unzip (`unzip`) | Debian package unzip (offered only if this device lists it) | **ADD** | split |
| OpenAI Codex CLI | OpenAI Codex CLI (`codex`) | official arm64 release (codex), checksum verified | **ADD** | AI coding agent; standalone static arm64 binary, NO Node.js; refuses to install without a published SHA-256 |
| Android SDK | Android SDK (`android-sdk`) | official arm64 release (androidsdk), checksum verified | **KEEP** | needs Java; kept as requested; command-line tools installable (needs Java), SHA-1 from Google index |
| Android NDK | Android NDK (`android-ndk`) | not available: The Android NDK only has a Linux x86-64 host toolchain; there is no Linux ARM64 host build. | **UNSUPPORTED** | kept as requested; only a Linux x86-64 host toolchain exists, Box64 route not verified |

Other existing tools kept: Box64, x86_64 libraries.

## Numbers

- Catalogue entries: **160** (before: 90): languages 108, databases 13, dev tools 39.
- Not available on this platform (static, with reason): 37. Alias cards with no installation of their own: 3 (F#, Visual Basic .NET, Cargo).
- Installable entries: 120. Unique software installations: about **118** (C and C++ are views over the GCC toolchain packages; entries like Swift, MySQL, MongoDB, Cassandra, CouchDB only become installable if the device repository has them).

## Shared dependency graph
```
GCC Toolchain -> C, C++, Objective-C, Fortran, Modula-2 (one gcc/g++ package set)
Clang/LLVM    -> can serve C, C++ ("via Clang")
OpenJDK       -> Kotlin, Scala, Groovy, Clojure, Maven, Gradle, Bazel, Android SDK
.NET SDK      -> C#, F#, VB.NET (F#/VB.NET are alias cards)
Node.js       -> TypeScript, CoffeeScript, ReScript, Yarn, pnpm, npm
Python        -> pip, pipx
PHP           -> Composer
Rust          -> Cargo (alias)
Box64         -> x86_64 libraries
```

## Installer and schema changes
- `alias` mechanism (one installation, several cards; actions, progress and uninstall always go to the owner). `kind` field (software type). Static `unsupported` entries with a platform/licence reason.
- Official ARM64 routes: Codex CLI (GitHub SHA-256 digest, refuses without one), Android SDK command-line tools (Google repository index, SHA-1, installed as `cmdline-tools/latest`, `ANDROID_HOME` exported), plus Dart, PowerShell, Julia, Kotlin, Deno, Bun, uv, .NET from the earlier round. npm-managed additions: CoffeeScript, ReScript.
- Shared-package uninstall protection unchanged and re-tested.

## Tests
DEV machine, mock apt/dpkg, re-run on the new catalogue: parallel installs, cancel, Java removal, Node/TypeScript blocked state, C/C++ shared uninstall, GCC umbrella uninstall - pass. Alias cards (Cargo mirrors Rust, actions go to the owner, uninstall via an alias with Rust absent starts nothing), Android index parser (sample), catalogue integrity (no duplicate ids, every requires/alias resolves), database kind labels - pass.
NOT tested: anything on the phone; real downloads of Codex / Android SDK; which new apt packages Debian 13 arm64 actually has (decided live on the device).
