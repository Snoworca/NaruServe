# usage: /usr/bin/python3 -I count.py <root> — JUnit totals per module (Homebrew python 3.15 has a broken expat here)
import glob,sys,os,xml.etree.ElementTree as E
root=sys.argv[1]; T=[0]*4
for p in glob.glob(root+'/build/test-results/**/*.xml',recursive=True)+glob.glob(root+'/NaruServe*/build/test-results/**/*.xml',recursive=True):
  r=E.parse(p).getroot()
  for i,k in enumerate(('tests','failures','errors','skipped')): T[i]+=int(r.get(k,0))
print("tests=%d failures=%d errors=%d skipped=%d"%tuple(T))
