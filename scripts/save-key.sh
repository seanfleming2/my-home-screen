#!/bin/bash
# Saves a TMDB key to .env without showing it, then fetches shows.
cd "$(dirname "$0")/.." || exit 1
printf 'Paste your TMDB API Read Access Token (it stays hidden), then press Return: '
read -rs token; echo
token="$(printf %s "$token" | tr -d '[:space:]')"
if [[ ! "$token" =~ ^[A-Za-z0-9._-]{20,}$ ]]; then echo "That doesn't look like a TMDB token. Nothing was saved."; exit 1; fi
(umask 077; printf 'TMDB_TOKEN=%s\n' "$token" > .env) && chmod 600 .env && echo "Saved to .env"
node scripts/fetch-shows.mjs
