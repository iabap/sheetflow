package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** One disposable, typed row snapshot per staged file. Never retain a workbook on the Java heap. */
public final class ParsedSource {
    record Key(String digest,String sheet,int header,Map<String,String> aliases){}
    record Snapshot(Key key,String sheet,List<String> fields,int count,long checksum){}
    private final Path path;
    private final long limit;
    private Snapshot snapshot;

    public ParsedSource(Path path,long size){
        this.path=path;
        limit=Math.min(24L*1024*1024,size*6);
    }

    // Read into the current engine, recreating origins for this plan. On eviction or an
    // incomplete file, discard the partial rows and use the original upload instead.
    synchronized Snapshot read(Key key,List<String> fields,List<Data> rows,long cells,
                               String source,String file,Runnable check){
        var saved=snapshot;
        int start=rows.size();
        if(saved==null||!saved.key.equals(key)||(fields!=null&&!fields.equals(saved.fields))
                ||start+saved.count>TabularReader.MAX_ROWS
                ||cells+(long)(start+saved.count)*saved.fields.size()>TabularReader.MAX_CELLS)return null;
        var crc=new CRC32();
        try(var in=new DataInputStream(new BufferedInputStream(new CheckedInputStream(Files.newInputStream(path),crc)))){
            for(int i=0;i<saved.count;i++){
                if(i%256==0)check.run();
                int number=in.readInt();
                var values=new LinkedHashMap<String,Object>();
                for(String field:saved.fields){
                    Object value=switch(in.readByte()){
                        case 0 -> null;
                        case 1 -> in.readUTF();
                        case 2 -> new BigDecimal(in.readUTF());
                        default -> throw new IOException("无效缓存");
                    };
                    values.put(field,value);
                }
                rows.add(new Data(values,List.of(new Origin(source,file,saved.sheet,number)),1));
            }
            if(in.read()!=-1||crc.getValue()!=saved.checksum)throw new IOException("缓存校验失败");
            return saved;
        }catch(IOException|NumberFormatException e){
            rows.subList(start,rows.size()).clear();
            snapshot=null;
            return null;
        }
    }

    synchronized void save(Key key,String sheet,List<String> fields,List<Data> rows){
        snapshot=null;
        var crc=new CRC32();
        try(var out=new DataOutputStream(new BufferedOutputStream(new CheckedOutputStream(Files.newOutputStream(path),crc)))){
            for(var row:rows){
                out.writeInt(row.origins().get(0).row());
                for(String field:fields){
                    Object v=row.values().get(field);
                    if(v==null)out.writeByte(0);
                    else {
                        out.writeByte(v instanceof BigDecimal?2:1);
                        out.writeUTF(v.toString());
                    }
                    if(out.size()>limit)throw new IOException("缓存超过限额");
                }
            }
        }catch(IOException e){
            try{Files.deleteIfExists(path);}catch(IOException ignored){ /* removed with the original */ }
            return;
        }
        snapshot=new Snapshot(key,sheet,List.copyOf(fields),rows.size(),crc.getValue());
    }
}
