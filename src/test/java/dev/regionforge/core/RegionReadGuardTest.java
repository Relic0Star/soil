package dev.regionforge.core;

import java.io.*;
import java.util.*;

final class RegionReadGuardTest {
    private int assertions;
    private void check(boolean ok) {
        assertions++;
        if(!ok) throw new AssertionError("Invalid detached read decision "+assertions);
    }
    int run() {
        var source=new ByteArrayInputStream(new byte[0]);
        var result=new DataInputStream(source);
        for(int code=-128;code<=127;code++)
            check(RegionReadGuard.memory((byte)code,source,result)==(code==1||code==2||code==3));
        check(!RegionReadGuard.memory((byte)2,null,result));
        check(!RegionReadGuard.memory((byte)2,source,null));
        check(!RegionReadGuard.memory((byte)2,new ByteArrayInputStream(new byte[0]) {},result));
        check(!RegionReadGuard.memory((byte)2,source,new DataInputStream(source) {}));
        check(!RegionReadGuard.memory((byte)2,InputStream.nullInputStream(),result));
        var custom=new LinkedHashMap<Object,Object>() {
            @Override public boolean containsKey(Object k){throw new AssertionError("custom lookup");}
            @Override public Object get(Object k){throw new AssertionError("custom read");}
            @Override public int size(){throw new AssertionError("custom size");}
        };
        check(!RegionReadGuard.nativeMap(custom));
        check(!RegionReadGuard.nativeMap(null));
        check(!RegionReadGuard.nativeMap(new HashMap<>()));
        check(RegionReadGuard.nativeMap(new LinkedHashMap<>()));
        return assertions;
    }
}
