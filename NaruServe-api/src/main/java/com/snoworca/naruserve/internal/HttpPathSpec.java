package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.routing.HttpPathPattern;
import com.snoworca.naruserve.routing.RegexPathPattern;
import java.util.*;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Validates every alternative before registration; only participating captures are decoded. */
// @req FR-ROUTE-018 AC-7; FR-ROUTE-019 AC-1 AC-2 AC-3 AC-6; FR-HTTP-027 AC-1 AC-2
final class HttpPathSpec {
    private final List<Object> patterns,sources;
    private final boolean end,mergeSlashes;
    /** Whether this is the prefix of a use or mount without a path. */
    final boolean rootPrefix;
    /** Of a prefix: the patterns that {@link CoveringPath#text} is compared with. */
    private final List<Object> covering;
    /** {@link #covering} for {@link CoveringPath#sent}; empty where {@link SentPrefix} finds two ways to cut the values. */
    private final List<Object> sent;
    /** {@link #sent} below a mount with a {@link #movable} end. */
    private final List<Object> sentBelowMovable;
    /** What a route written alike can be compared with, as {@link CoveringPath.Form#SENT} and as {@code PLAIN}; never empty. */
    // @req SEC-ROUTE-002 AC-10
    private final List<List<Object>> routed;
    /** The characters of a prefix that a route can write in another spelling. */
    // @req SEC-ROUTE-002 AC-11
    private final Set<String> twoSpellings;
    /** Of a prefix: whether it can end at more than one place of a path, so that a route can read on from another one. */
    // @req SEC-ROUTE-002 AC-2
    final boolean movable;
    /** {@link #covering} for {@link CoveringPath#folded()}; null when the letter case counts. */
    private final @Nullable List<Object> folded;
    /** Whether a literal of this prefix is written with escapes, so that even an ordinary path can need them decoded. */
    final boolean encoded;
    HttpPathSpec(Object source,boolean end,boolean sensitive,boolean strict) {
        this(source,end,sensitive,strict,null);
    }
    private HttpPathSpec(Object source,boolean end,boolean sensitive,boolean strict,
                         com.snoworca.naruserve.routing.RouterPolicy policy) {
        this.end=end;this.mergeSlashes=policy!=null && policy.mergeSlashes();
        List<Object> originals=new ArrayList<>();
        collect(Objects.requireNonNull(source,"path"),originals,Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>()));
        this.sources=Collections.unmodifiableList(originals);
        rootPrefix=!end && originals.size()==1 && ("".equals(originals.get(0)) || "/".equals(originals.get(0)));
        List<Object> compiled=new ArrayList<>(),decoded=new ArrayList<>(),asSent=new ArrayList<>(),wires=new ArrayList<>(),plains=new ArrayList<>(),folds=new ArrayList<>();boolean escapes=false,oneWay=true,oneWayBelow=true,ends=originals.size()!=1;
        Set<String> spelled=new LinkedHashSet<>();
        for(Object item:originals) {
            if(item instanceof String) {
                String path=(String)item;
                compiled.add(compile(mergeSlashes?mergePatternSlashes(path):path,sensitive,strict,policy==null || !end));
                if(!end) {
                    String literal=CoveringPath.pattern(path,CoveringPath.Form.DECODED),fold=CoveringPath.pattern(path,CoveringPath.Form.FOLDED);
                    escapes|=path.indexOf('%')>=0 && !literal.equals(path) || !sensitive && CoveringPath.foldsToAscii(literal);
                    decoded.add(compile(mergePatternSlashes(literal),sensitive,strict,true));
                    String wire=CoveringPath.pattern(path,CoveringPath.Form.SENT),plain=CoveringPath.pattern(path,CoveringPath.Form.PLAIN);
                    oneWay&=SentPrefix.isCutInOneWay(path,wire,originals.size()!=1,sensitive);
                    oneWayBelow&=SentPrefix.isCutInOneWay(path,wire,true,sensitive);
                    ends|=SentPrefix.hasMovableEnd(wire);
                    SentPrefix.addTwoSpellings(wire,sensitive,spelled);
                    Object wirePattern=compile(mergePatternSlashes(wire),sensitive,strict,true);
                    Object plainPattern=plain.equals(wire)?wirePattern:compile(mergePatternSlashes(plain),sensitive,strict,true);
                    asSent.add(wirePattern);wires.add(wirePattern);plains.add(plainPattern);
                    if(plainPattern!=wirePattern)asSent.add(plainPattern);
                    folds.add(compile(mergePatternSlashes(fold),sensitive,strict,true));
                }
            } else {
                Object pattern=item instanceof Pattern?RegexPathPattern.compile((Pattern)item):item;
                if(!end)spelled.addAll(CoveringPath.sentBare()); // its literals are not known
                compiled.add(pattern);decoded.add(pattern);asSent.add(pattern);wires.add(pattern);plains.add(pattern);ends=true; // a Pattern has its own rule for the letter case
            }
        }
        patterns=Collections.unmodifiableList(compiled);covering=decoded;sent=oneWay?asSent:Collections.emptyList();sentBelowMovable=oneWayBelow?asSent:Collections.emptyList();routed=wires.equals(plains)?Collections.singletonList(wires):Arrays.asList(wires,plains);twoSpellings=spelled;movable=ends;folded=sensitive?null:folds;encoded=escapes;
    }
    private HttpPathPattern compile(String path,boolean sensitive,boolean strict,boolean everyTrailingSlash) {
        if(!strict && !path.equals("/")) {
            int n=path.length();
            if(everyTrailingSlash)while(n>0 && path.charAt(n-1)=='/')n--;
            else if(n>0 && path.charAt(n-1)=='/')n--;
            path=path.substring(0,n);
        }
        return HttpPathPattern.compile(path,end,sensitive,!strict);
    }
    HttpPathSpec withPolicy(com.snoworca.naruserve.routing.RouterPolicy policy) {
        return new HttpPathSpec(sources,end,!policy.caseInsensitive(),end && !policy.ignoreTrailingSlash(),policy);
    }
    private static void collect(Object source,List<Object> output,Set<Object> visiting) {
        Objects.requireNonNull(source,"path alternative");
        if(source instanceof String || source instanceof Pattern || source instanceof RegexPathPattern){output.add(source);return;}
        if(!visiting.add(source))throw new IllegalArgumentException("cyclic path alternatives");
        try {
            if(source instanceof Object[])for(Object item:(Object[])source)collect(item,output,visiting);
            else if(source instanceof List<?>)for(Object item:(List<?>)source)collect(item,output,visiting);
            else throw new IllegalArgumentException("path must be String, Pattern, RegexPathPattern or ordered alternatives");
        }finally{visiting.remove(source);}
    }
    /** Preserve quoted parameter names and escaped grammar characters while merging literal separators. */
    private static String mergePatternSlashes(String source) {
        StringBuilder result=new StringBuilder();boolean quoted=false,slash=false;
        for(int i=0;i<source.length();i++) {
            char ch=source.charAt(i);
            if(ch=='\\' && i+1<source.length()) { result.append(ch).append(source.charAt(++i));slash=false;continue; }
            if(ch=='"')quoted=!quoted;
            if(ch=='/' && !quoted) { if(!slash)result.append(ch);slash=true; }
            else { result.append(ch);slash=false; }
        }
        return result.toString();
    }
    private static final class RawPath {
        final String value;final int[] offsets;
        RawPath(String raw) {
            StringBuilder value=new StringBuilder();int[] offsets=new int[raw.length()+1];int n=0;
            for(int i=0;i<raw.length();i++) {
                char ch=raw.charAt(i);value.append(ch);
                if(ch=='/')while(i+1<raw.length() && raw.charAt(i+1)=='/')i++;
                offsets[++n]=i+1;
            }
            this.value=value.toString();this.offsets=offsets;
        }
    }
    @Nullable Match match(String raw) {
        if(rootPrefix)return new Match("",0,0,Collections.emptyMap());
        RawPath normalized=mergeSlashes?new RawPath(raw):null;
        for(Object compiled:patterns) {
            String path;int start,end;Map<String,List<String>> captures;Set<String> wildcards;
            if(compiled instanceof HttpPathPattern) {
                HttpPathPattern.Match match=((HttpPathPattern)compiled).match(normalized==null?raw:normalized.value);
                if(match==null)continue;
                path=match.matchedPath();start=0;end=path.length();captures=match.captures();wildcards=match.wildcards();
                if(normalized!=null){end=normalized.offsets[end];path=raw.substring(0,end);}
            }else{
                RegexPathPattern.Match match=((RegexPathPattern)compiled).match(raw);
                if(match==null)continue;
                path=match.matchedPath();start=match.start();end=match.end();captures=match.captures();wildcards=Collections.emptySet();
            }
            return new Match(path,start,end,params(captures,wildcards,true));
        }
        return null;
    }
    /** The raw comparison of a use or mount: as {@link #match}, but the match must be a prefix up to a separator. */
    @Nullable Match matchPrefix(String raw) {
        Match match=match(raw);
        return match==null || match.start!=0 || match.end<raw.length() && raw.charAt(match.end)!='/'?null:match;
    }
    /**
     * The comparison of a use or mount with the path as sent, the prefix escaped as a client must send it and a route must
     * be written. The values are cut and decoded as a route does it. {@code belowMovable}: an enclosing mount is
     * {@link #movable}.
     */
    // @req SEC-ROUTE-001 AC-1 AC-2 AC-14 AC-15; SEC-ROUTE-002 AC-2
    @Nullable Match matchSent(CoveringPath path,boolean belowMovable) {
        if(rootPrefix)return null;
        List<Object> sent=belowMovable?sentBelowMovable:this.sent;
        try {
            Match match=matchCovering(path,path.sent,sent,true);
            // a Pattern takes the path as sent, and in a list SentPrefix allows no literal that needs the other spelling
            boolean single=sources.size()==1 && sources.get(0) instanceof String;
            return match!=null || !single || path.escaped().equals(path.sent)?match:matchCovering(path,path.escaped(),sent,true);
        }
        catch(PathDecodeException malformed) { return null; } // a value that cannot be decoded names nothing
    }
    /**
     * Whether a route written alike, with escapes, reads {@code path} otherwise than {@code used}, the match of this prefix,
     * or reads it at all where nothing matched. {@code sameRest}: the rest of the path counts as well.
     */
    // @req SEC-ROUTE-002 AC-10
    boolean isRoutedApart(CoveringPath path,String raw,@Nullable Match used,boolean sameRest) {
        if(rootPrefix)return false;
        // Where nothing matched, a Pattern takes the path as sent only; a list with a match has its own rule below.
        List<String> texts=new ArrayList<>();
        texts.add(path.sent);
        if(!path.escaped().equals(path.sent) && (used==null?!holdsPattern():sources.size()==1))texts.add(path.escaped());
        // the routes can have a policy that merges slashes also where the Router of this prefix has none
        if(!mergeSlashes && path.sent.contains("//"))for(String text:new ArrayList<>(texts))texts.add(new RawPath(text).value);
        if(used!=null && sources.size()!=1 && (sameRest || !used.params.isEmpty()) && SentPrefix.holdsBare(path.sent,twoSpellings)
                && !isRouted(path))return true;
        for(List<Object> patterns:routed) {
            for(String text:texts)if(isApart(path,text,patterns,raw,used,sameRest))return true;
        }
        return false;
    }
    private boolean holdsPattern() {
        for(Object source:sources)if(!(source instanceof String))return true;
        return false;
    }
    /** Whether a path of this list, written with escapes, matches the path as sent. */
    private boolean isRouted(CoveringPath path) {
        try {
            for(List<Object> patterns:routed) {
                if(matchCovering(path,path.sent,patterns,true)!=null)return true;
            }
            return false;
        }
        catch(PathDecodeException malformed) { return true; } // the route answers 400 itself
    }
    private boolean isApart(CoveringPath path,String text,List<Object> patterns,String raw,@Nullable Match used,boolean sameRest) {
        Match route;
        try { route=matchCovering(path,text,patterns,true); }
        catch(PathDecodeException malformed) { return false; } // the route answers 400 itself
        if(route==null)return false;
        return used==null || !CoveringPath.sameCaptures(used.params,route.params)
                || sameRest && !CoveringPath.sameRest(route.rest(raw),used.rest(raw));
    }
    /** Whether {@code path} holds a character of this prefix in both spellings, so that a route can match at the other one. */
    // @req SEC-ROUTE-002 AC-11
    boolean isSpelledInTwoWays(String path,boolean belowMovable) {
        return (isCutInTwoWays(belowMovable) || holdsPattern()) && SentPrefix.holdsBothSpellings(path,twoSpellings);
    }
    /** Whether a character with two spellings lets a route cut the values of this prefix in another way. */
    // @req SEC-ROUTE-002 AC-8
    boolean isCutInTwoWays(boolean belowMovable) { return (belowMovable?sentBelowMovable:sent).isEmpty(); }
    /** The comparison of a use or mount with the covering form; captures come out of it decoded already. */
    // @req SEC-ROUTE-001 AC-1 AC-2 AC-5 AC-13
    @Nullable Match matchCovering(CoveringPath path) {
        if(rootPrefix)return null; // the raw comparison always matches
        Match exact=matchCovering(path,path.text,covering,false);
        return exact!=null || folded==null || path.ascii && !encoded?exact:matchCovering(path,path.folded(),folded,false);
    }
    private @Nullable Match matchCovering(CoveringPath path,String text,List<Object> patterns,boolean decode) {
        String merged=mergeSlashes?new RawPath(text).value:text; // SEC-ROUTE-002 AC-1: as the routes read it
        for(Object compiled:patterns) {
            String matched;Map<String,List<String>> captures;Set<String> wildcards=Collections.emptySet();
            if(compiled instanceof HttpPathPattern) {
                HttpPathPattern.Match match=((HttpPathPattern)compiled).match(merged);
                if(match==null)continue;
                matched=match.matchedPath();captures=match.captures();wildcards=match.wildcards();
            }else{
                RegexPathPattern.Match match=((RegexPathPattern)compiled).match(text);
                if(match==null || match.start()!=0 || match.end()<text.length() && text.charAt(match.end())!='/')continue;
                matched=match.matchedPath();captures=match.captures();
            }
            return new Match(path.consumed(matched),path.rest(matched),params(captures,wildcards,decode),patterns==folded);
        }
        return null;
    }
    /** The values as a request holds them. */
    private static Map<String,Object> params(Map<String,List<String>> captures,Set<String> wildcards,boolean decode) {
        Map<String,Object> params=new LinkedHashMap<>();
        for(Map.Entry<String,List<String>> entry:captures.entrySet()) {
            List<String> values=new ArrayList<>();
            for(String value:entry.getValue()) {
                String decoded=decode?PercentDecoder.decode(value,false):value;
                if(decoded==null)throw new PathDecodeException(value);
                values.add(decoded);
            }
            params.put(entry.getKey(),wildcards.contains(entry.getKey())?values:values.get(0));
        }
        return HttpParameters.ordered(params);
    }
    static final class Match {
        final String matchedPath;final int start,end;
        final Map<String,Object> params;
        /** The path left for the layer when the covering form matched; null for a raw match. */
        final @Nullable String rest;
        /** Whether only the case-folded text matched, whose letters are not those the client sent. */
        final boolean folded;
        Match(String matchedPath,int start,int end,Map<String,Object> params) {
            this.matchedPath=matchedPath;this.start=start;this.end=end;this.params=params;this.rest=null;this.folded=false;
        }
        Match(String matchedPath,String rest,Map<String,Object> params,boolean folded) {
            this.matchedPath=matchedPath;this.start=0;this.end=0;this.params=params;this.rest=rest;this.folded=folded;
        }
        /** The path the layer sees after this match of {@code path}. */
        String rest(String path) {
            if(rest!=null)return rest;
            String left=path.substring(end);
            return left.isEmpty() || left.charAt(0)!='/'?"/"+left:left;
        }
    }
}
