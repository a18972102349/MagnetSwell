package io.magnetswell.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/** No native library, Android framework or network required. */
public final class CheckedMetadataTest {
    private static int checks;
    private static byte[] bytes(String s){return s.getBytes(StandardCharsets.ISO_8859_1);}
    private static String field(String s){return s.length()+":"+s;}
    private static String hash(String s)throws Exception{
        StringBuilder h=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-1").digest(bytes(s)))h.append(Integer.toHexString(256+(b&255)).substring(1));
        return h.toString();
    }
    private static void fail(byte[] data,String expected)throws Exception{
        try{CheckedMetadata.clean(data,expected);}
        catch(IOException ok){checks++;return;}
        throw new AssertionError("Malformed or mismatched metadata accepted");
    }
    private static void check(boolean b){
        if(!b)throw new AssertionError("Original info bytes not preserved");
        checks++;
    }
    public static void main(String[] args)throws Exception{
        String fake="d4:infodee",binary="\u0000\u00ff4:infoe\u0080///payload";
        String info="d6:lengthi42e4:name"+field(fake)+"12:piece lengthi16384e6:pieces"+field(binary)+"e";
        String expected=hash(info),minimal="d4:info"+info+"e";
        String supplied="d8:announce"+field("https://example.org/t")+"7:comment"+field(fake)
                +"5:nodesll9:127.0.0.1i1234eee4:info"+info+"8:url-listl"+field("http://127.0.0.1/files/")+"ee";
        byte[] response=bytes(supplied),clean=CheckedMetadata.clean(response,expected);
        check(Arrays.equals(clean,bytes(minimal)));
        check(Arrays.equals(CheckedMetadata.clean(clean,expected),clean));
        check(Arrays.equals(response,bytes(supplied)));
        fail(null,expected);fail(new byte[0],expected);fail(new byte[12*1024*1024+1],expected);
        for(String invalid:new String[]{null,"",hash("other"),expected.toUpperCase(java.util.Locale.ROOT),expected+"a"})
            fail(response,invalid);
        for(int len=1;len<response.length;len++)fail(Arrays.copyOf(response,len),expected);
        for(String malformed:new String[]{
                minimal+"e","l4:info"+info+"e","d1:xd4:info"+info+"ee",
                "d4:info"+info+"4:info"+info+"e","d4:info"+field(info)+"e",
                "d04:info"+info+"e","d4:info"+info+"1:xdiee","d4:info"+info+"1:x9999999999999:ae"})
            fail(bytes(malformed),expected);
        for(String bad:new String[]{"li1ee","4:info","d1:ai01ee","d1:ai-0ee","d1:aiee","d1:ai-ee",
                "d1:ai9999999999999999999999ee","d1:a:e","d1:a01:xe","d1:bi2e1:ai3ee",
                "d7:privatei0e7:privatei1ee","d1:ad1:xi1e1:xi2eee"}){
            fail(bytes("d4:info"+bad+"e"),hash(bad));
        }
        StringBuilder deep=new StringBuilder("d1:x");
        for(int i=0;i<100;i++)deep.append('l');
        for(int i=0;i<100;i++)deep.append('e');
        fail(bytes(deep+"4:info"+info+"e"),expected);
        StringBuilder wide=new StringBuilder("d1:xl");
        for(int i=0;i<400000;i++)wide.append("0:");
        fail(bytes(wide+"e4:info"+info+"e"),expected);
        System.out.println("CheckedMetadata: "+checks+" checks passed");
    }
}
