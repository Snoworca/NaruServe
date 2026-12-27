import glob,sys,xml.etree.ElementTree as ET
for f in sorted(glob.glob(sys.argv[1]+'/*.xml')):
    for c in ET.parse(f).getroot().iter('testcase'):
        for x in c.iter('failure'):
            ls=[l for l in (x.get('message') or '').split('\n') if l.strip()]
            i=next((k for k,l in enumerate(ls) if 'What went wrong' in l),None)
            print('##',c.get('name'),'\n  ',' | '.join(ls[:2])[:260])
            if i is not None: print('   ...',' | '.join(ls[i:i+9])[:800])
