#!/usr/bin/env bash
set -euo pipefail
curl --proto '=https' -fsSL --retry 3 --max-time 180 \
  https://github.com/google/bundletool/releases/download/1.18.3/bundletool-all-1.18.3.jar -o bundletool.jar
echo 'a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29  bundletool.jar' | sha256sum --check -
while IFS=$'\t' read -r name digest signer; do
  case "$name" in
    ferride-*) repo=ferride; package=dev.ferride ;;
    ferrux-*) repo=ferrux; package=dev.ferrux ;;
    gitlab-mobile-*) repo=gitlab-mobile; package=com.cboyxd.gitlab ;;
    *) exit 1 ;;
  esac
  file="artifacts/updated/$repo/$name"
  echo "${digest#sha256:}  $file" | sha256sum --check -
  java .github/scripts/VerifyBundle.java "$file" "$signer" | tee -a results/bundle-signers.tsv
  java -jar bundletool.jar validate --bundle="$file" | tee "results/$name-validation.txt"
  java -jar bundletool.jar dump manifest --bundle="$file" --module=base > "results/$name-manifest.xml"
  python3 - "$name" "$package" <<'PY'
import sys,xml.etree.ElementTree as E
name,package = sys.argv[1:]
root = E.parse("results/"+name+"-manifest.xml").getroot()
android = '{http://schemas.android.com/apk/res/android}'
assert root.get("package") == package and root.get(android+'versionName') == name.rsplit('-',1)[1][:-4]
assert root.find("application").get(android+'debuggable','false') == 'false'
print("Validated release", name, package, root.get(android+"versionCode"))
PY
done < results/bundles.tsv
test "$(wc -l < results/bundle-signers.tsv)" = 3
