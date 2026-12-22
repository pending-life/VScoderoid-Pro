# Tools & Runtimes store - report

## Honest answer to "are download / install / delete statuses fake?"
No status is invented. Download progress = real bytes written by our own HTTP downloads (total from apt's `--print-uris`, or the server's Content-Length).
Install/uninstall percentage = apt's own `pmstatus` stream. Where no real number exists (npm, vendor extraction, .NET installer) the card shows a spinner and no percentage.
Sizes before install come from `apt-get -s` (download) and are labelled "estimate" (installed). After install the size is measured (dpkg Installed-Size, `du` for official/npm installs).
Every operation ends with a fresh check of the real system; success is reported only if that check passes.
**None of this has been run on a phone** (see Tests).

## Issues found and root causes
| Issue | Root cause | Fix |
|---|---|---|
| Java could not be uninstalled | Uninstall removed only the meta-package `default-jdk-headless`; the real JDK (`openjdk-21-jre-headless` etc.) stayed, so Java still ran and stayed "Ready". Removal never needs the internet (it is local); it is slow because dpkg deletes thousands of files under PRoot. | Removal targets = tool packages + the packages that own the executables (`dpkg -S`), with `--autoremove`; confirmation lists everything; success only if the program is really gone. |
| "Installing - Removing Java" | Removal reused the "installing" progress phase | Separate `uninstalling` phase and label, real apt percentage |
| "Java is already queued or running", stale "Starting..." | Optimistic UI lock; messages did not say which operation owned the tool | One job per tool in the backend; UI renders only backend job state; the conflict message names the running operation |
| Node.js showed Repair without being installed | `nodejs` package present but the catalogue also demanded `npm`; any "package but no program" was labelled Repair | New states: Partially installed ("Finish install") vs Needs repair (program exists but fails its check, or dpkg --audit lists the package) |
| Raw package names changing next to the percentage | Progress text came from apt messages | Card shows only a stable stage word (Downloading / Installing / Configuring / Uninstalling / Verifying); raw output only in Details > Logs |
| No Cancel | Not implemented | Cancel while Waiting / Preparing / Downloading (aborts our own downloads, removes partial files, re-checks state). While dpkg writes, Cancel is not offered and the card says so |
| Only one install at a time | Single global queue | Up to 3 jobs download in parallel; only the dpkg/apt-write step is serialised in one lane (dpkg cannot run twice) |
| Sizes unknown | Not shown | Download size (+ dependency tools) and estimated installed size before; measured size after |
| Warning triangles on normal tools | Dependencies and notes were shown as warnings | Dependencies are neutral text ("Requires Node.js"); warning colour only for genuine problems |
| Many "Unsupported" | Anything absent from the default package list was marked Unsupported | Availability checked live; unavailable tools move to a collapsed "Not available on this device" section with a truthful reason; official-arm64 routes added (Dart, PowerShell, Julia, Kotlin, .NET, Deno, Bun, uv) |
| Java logo wrong, dark logos greyed | Logo was recoloured | Logos sit on a light tile in their own colours; Java uses a hand-drawn two-colour cup mark (replace with a licensed asset if you need the exact trademark art) |
| Big heading, big search box, refresh button, clipped tab, cards under the status bar | Layout | Compact title, one search icon (global search), overflow menu (Refresh / Update lists / Terminal), 3 equal tabs, bottom padding so the last card is reachable |

## Catalogue (87 entries)
| Name | Category | Install route / status |
|---|---|---|
| Python | Language | Debian package python3, python3-pip, python3-venv (offered only if this device's Debian 13 arm64 lists contain it) |
| Java | Language | Debian package default-jdk-headless (offered only if this device's Debian 13 arm64 lists contain it) |
| Node.js | Language | Debian package nodejs, npm (offered only if this device's Debian 13 arm64 lists contain it) |
| TypeScript | Language | npm global package |
| C | Language | Debian package gcc, libc6-dev (offered only if this device's Debian 13 arm64 lists contain it) |
| C++ | Language | Debian package g++, libc6-dev (offered only if this device's Debian 13 arm64 lists contain it) |
| Objective-C | Language | Debian package gobjc (offered only if this device's Debian 13 arm64 lists contain it) |
| C# | Language | Official arm64 release (dotnet), checksum verified at install time |
| F# | Language | Debian package fsharp (offered only if this device's Debian 13 arm64 lists contain it) - note: F# is not in the Debian 13 arm64 archive (checked on this device). |
| Go | Language | Debian package golang-go (offered only if this device's Debian 13 arm64 lists contain it) |
| PHP | Language | Debian package php-cli (offered only if this device's Debian 13 arm64 lists contain it) |
| Ruby | Language | Debian package ruby (offered only if this device's Debian 13 arm64 lists contain it) |
| Rust | Language | Debian package rustc, cargo (offered only if this device's Debian 13 arm64 lists contain it) |
| Kotlin | Language | Official arm64 release (kotlin), checksum verified at install time |
| Swift | Language | Debian package swiftlang (offered only if this device's Debian 13 arm64 lists contain it) - note: No verified install route for Debian 13 arm64 yet: not in the Debian archive on this device, and swift.org toolchains are not verified for this system. |
| Dart | Language | Official arm64 release (dart), checksum verified at install time |
| R | Language | Debian package r-base-core (offered only if this device's Debian 13 arm64 lists contain it) |
| Perl | Language | Debian package perl (offered only if this device's Debian 13 arm64 lists contain it) |
| Lua | Language | Debian package lua5.4 (offered only if this device's Debian 13 arm64 lists contain it) |
| Julia | Language | Official arm64 release (julia), checksum verified at install time |
| Scala | Language | Debian package scala (offered only if this device's Debian 13 arm64 lists contain it) |
| Haskell | Language | Debian package ghc (offered only if this device's Debian 13 arm64 lists contain it) |
| Elixir | Language | Debian package elixir (offered only if this device's Debian 13 arm64 lists contain it) |
| Erlang | Language | Debian package erlang (offered only if this device's Debian 13 arm64 lists contain it) |
| Fortran | Language | Debian package gfortran (offered only if this device's Debian 13 arm64 lists contain it) |
| COBOL | Language | Debian package gnucobol4 (offered only if this device's Debian 13 arm64 lists contain it) |
| Zig | Language | Debian package zig (offered only if this device's Debian 13 arm64 lists contain it) |
| Nim | Language | Debian package nim (offered only if this device's Debian 13 arm64 lists contain it) |
| D | Language | Debian package ldc (offered only if this device's Debian 13 arm64 lists contain it) |
| OCaml | Language | Debian package ocaml (offered only if this device's Debian 13 arm64 lists contain it) |
| Clojure | Language | Debian package clojure (offered only if this device's Debian 13 arm64 lists contain it) |
| Groovy | Language | Debian package groovy (offered only if this device's Debian 13 arm64 lists contain it) |
| Racket | Language | Debian package racket (offered only if this device's Debian 13 arm64 lists contain it) |
| Prolog | Language | Debian package swi-prolog (offered only if this device's Debian 13 arm64 lists contain it) |
| Tcl | Language | Debian package tcl (offered only if this device's Debian 13 arm64 lists contain it) |
| Pascal | Language | Debian package fpc (offered only if this device's Debian 13 arm64 lists contain it) |
| Ada | Language | Debian package gnat (offered only if this device's Debian 13 arm64 lists contain it) |
| Octave | Language | Debian package octave (offered only if this device's Debian 13 arm64 lists contain it) |
| Assembly (NASM) | Language | Debian package nasm (offered only if this device's Debian 13 arm64 lists contain it) |
| Common Lisp | Language | Debian package sbcl (offered only if this device's Debian 13 arm64 lists contain it) |
| Scheme | Language | Debian package guile-3.0 (offered only if this device's Debian 13 arm64 lists contain it) |
| Deno | Language | Official arm64 release (deno), checksum verified at install time |
| Bun | Language | Official arm64 release (bun), checksum verified at install time |
| Bash | Language | Debian package bash (offered only if this device's Debian 13 arm64 lists contain it) |
| PowerShell | Language | Official arm64 release (powershell), checksum verified at install time |
| SQLite | Database | Debian package sqlite3 (offered only if this device's Debian 13 arm64 lists contain it) |
| PostgreSQL | Database | Debian package postgresql (offered only if this device's Debian 13 arm64 lists contain it) |
| MySQL | Database | Debian package mysql-server (offered only if this device's Debian 13 arm64 lists contain it) - note: Debian does not ship MySQL (MariaDB is the compatible replacement). Oracle's own repository is not verified for Debian 13 arm64 yet. |
| MariaDB | Database | Debian package mariadb-server (offered only if this device's Debian 13 arm64 lists contain it) |
| MongoDB | Database | Debian package mongodb-server (offered only if this device's Debian 13 arm64 lists contain it) - note: Not in the Debian archive. MongoDB publishes arm64 packages only for specific Debian releases; no verified route for Debian 13 yet. |
| Redis | Database | Debian package redis-server (offered only if this device's Debian 13 arm64 lists contain it) |
| Valkey | Database | Debian package valkey-server (offered only if this device's Debian 13 arm64 lists contain it) |
| Memcached | Database | Debian package memcached (offered only if this device's Debian 13 arm64 lists contain it) |
| SQL Server | Database | Not available (static): SQL Server for Linux is published for x86-64 only. |
| Oracle Database | Database | Not available (static): Oracle publishes ARM64 database builds only for Oracle Linux; there is no Debian package. |
| Cassandra | Database | Debian package cassandra (offered only if this device's Debian 13 arm64 lists contain it) - note: Not in the Debian archive. The Apache repository needs Java 17 and is not verified under PRoot yet. |
| CouchDB | Database | Debian package couchdb (offered only if this device's Debian 13 arm64 lists contain it) - note: Not in the Debian archive. The Apache CouchDB repository has no verified Debian 13 arm64 packages yet. |
| Mosquitto | Database | Debian package mosquitto (offered only if this device's Debian 13 arm64 lists contain it) |
| Git | Dev tool | Debian package git (offered only if this device's Debian 13 arm64 lists contain it) |
| GitHub CLI | Dev tool | Debian package gh (offered only if this device's Debian 13 arm64 lists contain it) |
| Make | Dev tool | Debian package make (offered only if this device's Debian 13 arm64 lists contain it) |
| CMake | Dev tool | Debian package cmake (offered only if this device's Debian 13 arm64 lists contain it) |
| Ninja | Dev tool | Debian package ninja-build (offered only if this device's Debian 13 arm64 lists contain it) |
| Meson | Dev tool | Debian package meson (offered only if this device's Debian 13 arm64 lists contain it) |
| Clang | Dev tool | Debian package clang (offered only if this device's Debian 13 arm64 lists contain it) |
| GDB | Dev tool | Debian package gdb (offered only if this device's Debian 13 arm64 lists contain it) |
| Valgrind | Dev tool | Debian package valgrind (offered only if this device's Debian 13 arm64 lists contain it) |
| Maven | Dev tool | Debian package maven (offered only if this device's Debian 13 arm64 lists contain it) |
| Gradle | Dev tool | Debian package gradle (offered only if this device's Debian 13 arm64 lists contain it) |
| Composer | Dev tool | Debian package composer (offered only if this device's Debian 13 arm64 lists contain it) |
| npm | Dev tool | Debian package npm (offered only if this device's Debian 13 arm64 lists contain it) |
| Yarn | Dev tool | npm global package |
| pnpm | Dev tool | npm global package |
| uv | Dev tool | Official arm64 release (uv), checksum verified at install time |
| pipx | Dev tool | Debian package pipx (offered only if this device's Debian 13 arm64 lists contain it) |
| curl | Dev tool | Debian package curl (offered only if this device's Debian 13 arm64 lists contain it) |
| wget | Dev tool | Debian package wget (offered only if this device's Debian 13 arm64 lists contain it) |
| jq | Dev tool | Debian package jq (offered only if this device's Debian 13 arm64 lists contain it) |
| ripgrep | Dev tool | Debian package ripgrep (offered only if this device's Debian 13 arm64 lists contain it) |
| tmux | Dev tool | Debian package tmux (offered only if this device's Debian 13 arm64 lists contain it) |
| Vim | Dev tool | Debian package vim (offered only if this device's Debian 13 arm64 lists contain it) |
| nano | Dev tool | Debian package nano (offered only if this device's Debian 13 arm64 lists contain it) |
| htop | Dev tool | Debian package htop (offered only if this device's Debian 13 arm64 lists contain it) |
| ShellCheck | Dev tool | Debian package shellcheck (offered only if this device's Debian 13 arm64 lists contain it) |
| zip & unzip | Dev tool | Debian package zip, unzip (offered only if this device's Debian 13 arm64 lists contain it) |
| Android SDK | Dev tool | Not available (static): Google ships the SDK platform-tools/build-tools (adb, aapt2) only as x86-64 Linux programs, which cannot run on ARM64. |
| Android NDK | Dev tool | Not available (static): The Android NDK only has a Linux x86-64 host toolchain; there is no Linux ARM64 host build. |

"Verified" for Debian entries means: checked live against this device's Debian 13 arm64 package lists when the screen opens; the entry is installable only if the package exists there.
Official-release entries were NOT downloaded in my environment (no network); their resolvers are written against the vendors' published release and checksum files.

## Tests
**Automated, development machine, mock apt/dpkg (x86 sandbox, not Android):** three installs at once -> 3 parallel downloads, never more than one dpkg step, zero lock collisions; interrupted dpkg recovered first;
duplicate and conflicting requests refused with the right message; Cancel during download (partials removed, no apt install ran, state re-checked: Not installed); Cancel during install refused honestly;
Java uninstall removes `default-jdk-headless` AND `openjdk-21-jre-headless`, verified gone, phases only `uninstalling`; uninstall of a not-installed tool starts nothing; a failed install ends with the real error and no stuck state.
**Headless browser:** layout, search icon and global search, card height stays 117 px while progress changes, Install locks on tap, Cancel posts a cancel.
**Emulator / real Android phone: NOT RUN.**

## Phone test checklist S1-S12 (please run and send a recording)
S1 install a tool - S2 Cancel while downloading - S3 install TypeScript (dependency prompt) - S4 `sudo apt install python3` in the terminal appears in the store - S5 Update - S6 Uninstall from the store -
S7 `sudo apt remove` in the terminal updates the store - S8 tap Install twice quickly - S9 uninstall something not installed - S10 install then fully remove Java - S11 start 3 installs together - S12 scroll, search, tabs, Details/Logs.

## Remaining limitations
- No device verification yet. The real cause of the original interrupted dpkg state is unproven; recovery logs will show it.
- MySQL, MongoDB, Cassandra, CouchDB, Swift, F# have no verified Debian 13 arm64 route; shown as not available with the reason, not claimed impossible.
- Update detection exists for apt tools (against current lists); official/npm tools use "Check for update".
- Removal uses `--autoremove`; the confirmation lists exactly what goes, including now-unused automatic dependencies.
- Database "Ready" means the programs run; running a database server under PRoot is not checked.
