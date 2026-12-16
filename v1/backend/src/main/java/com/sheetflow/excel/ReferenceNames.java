package com.sheetflow.excel;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Local name matching is separate from cell matching. No literal substring from the
 * archive is ever returned. Only fields, separators and public document types can
 * be assembled into a pattern. An unknown prefix/suffix suppresses the whole hint.
 */
final class ReferenceNames {
    private static final List<String> PUBLIC=List.of(" ","-","_",".","(",")","（","）","【","】",
            "询证函","对账单","明细表","汇总表","结算单","通知单","清单","报表");
    private static final Pattern UNSAFE=Pattern.compile("[\\p{Cc}\\p{Cf}<>:\"/\\\\|?*{}]");
    private record Token(String pattern,List<String> values,boolean group){}
    private record Candidate(String from,String by,String pattern){}
    private final List<String> names;
    private final Set<Candidate> candidates=new LinkedHashSet<>();
    private int budget=60000;
    private long remainingCells=2_000_000L;
    ReferenceNames(List<String> files){
        names=files.stream().map(s->s==null?"":s.replaceFirst("(?i)\\.xlsx$","")).toList();
    }
    private boolean available(){
        return names.size()>=2&&new HashSet<>(names).size()==names.size()&&names.stream().allMatch(n->!n.isBlank()&&n.length()<=120);
    }
    private static Token token(String column,List<List<Map<String,Object>>> groups,boolean key){
        if(!key&&(column.isBlank()||UNSAFE.matcher(column).find()||Set.of("序号","分组","流水号").contains(column)))return null;
        var values=new ArrayList<String>();
        for(var group:groups){
            String value=FlowEngine.display(group.get(0).get(column));
            if(value.isBlank()||value.length()>120||UNSAFE.matcher(value).find())return null;
            for(var row:group)if(!value.equals(FlowEngine.display(row.get(column))))return null;
            values.add(Normalizer.normalize(value,Normalizer.Form.NFC));
        }
        return new Token(key?"{分组}":"{"+column+"}",values,key);
    }
    void check(String from,String by,Collection<String> columns,List<List<Map<String,Object>>> groups,int[] order){
        if(by==null||!available()||budget<=0||candidates.size()>1)return;
        remainingCells-=(long)groups.stream().mapToInt(List::size).sum()*columns.size();
        if(remainingCells<0)return;
        var key=token(by,groups,true);
        if(key==null)return;
        var tokens=new ArrayList<Token>();
        tokens.add(key);
        if(key.values.stream().allMatch(v->v.matches("0|[1-9][0-9]*"))&&key.values.stream().anyMatch(v->v.length()==1)){
            var padded=key.values.stream().map(v->v.length()==1?"0"+v:v).toList();
            tokens.add(new Token("{分组:02}",padded,true));
        }
        for(String col:columns)if(!col.equals(by)){
            var field=token(col,groups,false);
            if(field!=null)tokens.add(field);
        }
        for(String literal:PUBLIC)tokens.add(new Token(literal,Collections.nCopies(names.size(),literal),false));
        // Without a verified cell pairing, require the complete leading key to identify
        // exactly one file for each group, before checking the rest of the filename.
        if(order==null){
            for(var t:tokens)if(t.group){
                int[] byPrefix=prefixOrder(t.values);
                if(byPrefix!=null)search(from,by,tokens,byPrefix,"",new int[names.size()],false,0);
            }
        }else search(from,by,tokens,order,"",new int[names.size()],false,0);
    }
    private int[] prefixOrder(List<String> keys){
        int[] order=new int[names.size()];
        var used=new HashSet<Integer>();
        for(int i=0;i<keys.size();i++){
            String key=keys.get(i);
            int found=-1;
            for(int j=0;j<names.size();j++){
                String name=names.get(j);
                if(!name.startsWith(key)||name.length()>key.length()&&Character.isLetterOrDigit(name.charAt(key.length())))continue;
                if(found>=0)return null;
                found=j;
            }
            if(found<0||!used.add(found))return null;
            order[i]=found;
        }
        return order;
    }
    private void search(String from,String by,List<Token> tokens,int[] order,String pattern,int[] offsets,boolean group,int depth){
        if(pattern.length()>160||depth>16)return;
        if(offsets[0]==names.get(order[0]).length()){
            if(!group)return;
            for(int i=1;i<order.length;i++)if(offsets[i]!=names.get(order[i]).length())return;
            candidates.add(new Candidate(from,by,pattern));
            return;
        }
        next:for(var t:tokens){
            if(--budget<=0||candidates.size()>1)return;
            if(group&&t.group)continue;
            for(int i=0;i<order.length;i++)
                if(!names.get(order[i]).startsWith(t.values.get(i),offsets[i]))continue next;
            int[] next=offsets.clone();
            for(int i=0;i<next.length;i++)next[i]+=t.values.get(i).length();
            search(from,by,tokens,order,pattern+t.pattern,next,group||t.group,depth+1);
        }
    }
    void write(ObjectNode result){
        if(!available())result.put("filenameStatus","insufficient");
        else if(budget<=0||remainingCells<0)result.put("filenameStatus","partial").put("partial",true);
        else if(candidates.isEmpty())result.put("filenameStatus","unverified");
        else if(candidates.size()>1)result.put("filenameStatus","ambiguous");
        else{
            var c=candidates.iterator().next();
            result.put("filenameStatus","verified");
            result.putObject("filenameCandidate").put("from",c.from).put("by",c.by)
                    .put("pattern",c.pattern).put("checkedFiles",names.size());
        }
    }
}
