# Trykker på knappen med gitt tekst i en uiautomator-dump: python3 tap.py dump.xml "Oppdater"
import re, subprocess, sys
xml = open(sys.argv[1], encoding="utf-8").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = re.search(r'text="([^"]*)"', n)
    if t and t.group(1).lower() == sys.argv[2].lower():
        b = list(map(int, re.findall(r'\d+', re.search(r'bounds="([^"]*)"', n).group(1))))
        x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
        print("tap", sys.argv[2], x, y)
        subprocess.run(["adb", "shell", "input", "tap", str(x), str(y)])
        sys.exit(0)
print("fant ikke", sys.argv[2])
sys.exit(1)
