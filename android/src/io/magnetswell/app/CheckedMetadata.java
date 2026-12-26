package io.magnetswell.app;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Read an untrusted v1 metadata cache response without trusting any network hints.
 *  Libtorrent still validates the file layout, private flag and any v2 identity. */
final class CheckedMetadata {
    private static final int MAX_BYTES=12*1024*1024, MAX_DEPTH=48, MAX_TOKENS=400_000;
    private static final byte[] HEADER={'d','4',':','i','n','f','o'};
    private final byte[] data;
    private int pos,tokens;

    private CheckedMetadata(byte[] data){this.data=data;}
    private static IOException invalid(){return new IOException("备用文件列表格式无效或超过限制");}

    static byte[] clean(byte[] raw,String expectedLowerHexV1)throws IOException{
        if(raw==null||raw.length==0||raw.length>MAX_BYTES||expectedLowerHexV1==null
                ||expectedLowerHexV1.length()!=40||!expectedLowerHexV1.matches("[0-9a-f]{40}"))throw invalid();
        return new CheckedMetadata(raw).extract(expectedLowerHexV1);
    }

    private byte[] extract(String expected)throws IOException{
        if(!take('d'))throw invalid();
        int start=-1,end=-1;
        while(!take('e')){
            int key=string();
            boolean info=pos-key==4&&data[key]=='i'&&data[key+1]=='n'&&data[key+2]=='f'&&data[key+3]=='o';
            if(info){
                if(start!=-1||peek()!='d')throw invalid();
                start=pos;
            }
            skip(1,info);
            if(info)end=pos;
        }
        if(start<0||pos!=data.length)throw invalid();
        // Hash the original bytes, never a decoded/re-encoded approximation.
        MessageDigest hash;
        try{hash=MessageDigest.getInstance("SHA-1");}
        catch(NoSuchAlgorithmException e){throw new IOException(e);}
        hash.update(data,start,end-start);
        byte[] digest=hash.digest();
        for(int i=0;i<digest.length;i++){
            int octet=16*Character.digit(expected.charAt(i*2),16)+Character.digit(expected.charAt(i*2+1),16);
            if(octet!=(digest[i]&255))throw new IOException("备用文件列表与磁力链接不匹配");
        }
        byte[] result=new byte[HEADER.length+end-start+1];
        System.arraycopy(HEADER,0,result,0,HEADER.length);
        System.arraycopy(data,start,result,HEADER.length,end-start);
        result[result.length-1]='e';
        return result;
    }

    private int peek()throws IOException{
        if(pos>=data.length)throw invalid();
        return data[pos]&255;
    }
    private boolean take(char c)throws IOException{
        if(peek()!=c)return false;
        pos++;return true;
    }
    private void token()throws IOException{
        if(++tokens>MAX_TOKENS)throw invalid();
    }
    // Return the payload offset. Strings can contain arbitrary bytes and fake keys.
    private int string()throws IOException{
        token();
        int start=pos,size=0;
        while(!take(':')){
            int digit=data[pos++]-'0';
            if(digit<0||digit>9||(size==0&&pos-start>1))throw invalid();
            size=size*10+digit;
            if(size>data.length)throw invalid();
        }
        if(pos==start+1||size>data.length-pos)throw invalid();
        int bytes=pos;pos+=size;
        return bytes;
    }
    private void integer()throws IOException{
        boolean negative=take('-');
        if(take('0')){
            if(negative||!take('e'))throw invalid();
            return;
        }
        int first=pos;
        while(!take('e')){
            int digit=data[pos++]-'0';
            if(digit<0||digit>9||pos-first>19)throw invalid();
        }
        if(pos==first+1)throw invalid();
    }
    private boolean increasing(int a,int aEnd,int b,int bEnd){
        while(a<aEnd&&b<bEnd){
            int diff=(data[a++]&255)-(data[b++]&255);
            if(diff!=0)return diff<0;
        }
        return a==aEnd&&b<bEnd;
    }
    private void skip(int depth,boolean insideInfo)throws IOException{
        if(depth>MAX_DEPTH)throw invalid();
        if(take('d')){
            token();
            int last=-1,lastEnd=-1;
            while(!take('e')){
                int key=string();
                // Prevent duplicate or ambiguous fields inside the retained dictionary.
                if(insideInfo&&last>=0&&!increasing(last,lastEnd,key,pos))throw invalid();
                last=key;lastEnd=pos;
                skip(depth+1,insideInfo);
            }
        }else if(take('l')){
            token();
            while(!take('e'))skip(depth+1,insideInfo);
        }else if(take('i')){
            token();integer();
        }else string();
    }
}
