import sys
def sub(f,pairs):
    t=open(f).read()
    for a,b in pairs:
        assert t.count(a)==1,(f,t.count(a),a); t=t.replace(a,b)
    open(f,'w').write(t)
if 'test' in sys.argv:
    sub('src/test/java/com/snoworca/naruserve/build/BuildChecksTest.java',[
('''GenericStub<String>> all; }\\n");
''','''GenericStub<String>> all; }\\n");
        // Only the signature names these bounds, each behind a type parameter whose own name holds an L.
        addSource(dir + "EngineInClassBound.java", pkg
                + "class EngineInClassBound<L extends com.snoworca.tinyhttpd.TlsConfig> { }\\n");
        addSource(dir + "EngineInMethodBound.java", pkg
                + "abstract class EngineInMethodBound {\\n"
                + "  abstract <LISTENER extends com.snoworca.tinyhttpd.TlsConfig> void on(Class<LISTENER> c);\\n}\\n");
'''),
('''            "EngineInNestedSignature -> com/snoworca/tinyhttpd/GenericStub"}) {''','''            "EngineInNestedSignature -> com/snoworca/tinyhttpd/GenericStub",
            "EngineInClassBound -> com/snoworca/tinyhttpd/TlsConfig",
            "EngineInMethodBound -> com/snoworca/tinyhttpd/TlsConfig"}) {''')])
if 'impl' in sys.argv:
    sub('build.gradle',[(r'(s =~ /L([^;<>()\[\]]+)[;<]/)',r'(s =~ /L([^:;<>()\[\]]+)[;<]/)')])
