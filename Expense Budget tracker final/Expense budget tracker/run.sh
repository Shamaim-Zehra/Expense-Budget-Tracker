#!/bin/sh
cd "$(dirname "$0")" || exit 1
javac -d out src/com/tracker/*.java && java -cp out com.tracker.WebApp
