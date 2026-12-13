#!/usr/bin/env bash
# Прогоняет все модели и сверяет ответы со строкой «ОЖИДАЕМ» в каждой.
# Нужен ProVerif 2.05: nix shell nixpkgs#proverif -c ./check.sh
cd "$(dirname "$0")" || exit 1
fail=0
for f in "${@:-*.pv}"; do for m in $f; do
  want=$(sed -n 's/.*ОЖИДАЕМ: \(.*\) \*).*/\1/p' "$m")
  libs=(-lib common.pvl)
  case $m in v1*) libs+=(-lib v1.pvl) ;; v2*) libs+=(-lib v2.pvl) ;; esac
  out=$(timeout "${LIMIT:-600}" proverif "${libs[@]}" "$m" 2>&1)
  got=$(grep '^RESULT' <<<"$out" | grep -oE 'is (true|false)|cannot be proved' |
        sed 's/^is //; s/cannot be proved/unknown/' | xargs)
  if [ -n "$want" ] && [ "$want" = "$got" ]; then echo "верно   $m: $got"
  else fail=1; echo "НЕ ТАК  $m: ждали «$want», вышло «$got»"; grep -E '^(RESULT|Error|File)' <<<"$out" | head -8; fi
done; done
exit $fail
