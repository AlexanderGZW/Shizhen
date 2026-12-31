package app.shizhen.lan;

import java.util.*;

// Built once per manifest entry, on the network worker.
final class RestoreSearch {
    static final Set<String> RAW=new HashSet<>(Arrays.asList("dng cr2 cr3 crw nef nrw arw sr2 srf raf rw2 orf pef srw 3fr fff iiq rwl mrw erf kdc dcr raw".split(" ")));
    static final Set<String> TYPES=new HashSet<>(Arrays.asList("jpg jpeg jfif png webp bmp avif heic heif hif".split(" ")));
    static {TYPES.addAll(RAW);}
    final String name,ext,day;
    RestoreSearch(String filename,int date){
        name=filename.toLowerCase(Locale.ROOT);
        ext=name.substring(name.lastIndexOf('.')+1);
        day=date>=10000101&&date<=99991231?Integer.toString(date):"";
    }
    static final class Query {
        final ArrayList<java.util.function.Predicate<RestoreSearch>> tests=new ArrayList<>();
        Query(String query){
            for(String term:query.trim().toLowerCase(Locale.ROOT).split("\\s+")){
                if(term.isEmpty())continue;
                String type=term.startsWith(".")?term.substring(1):term;
                if(term.equals("raw"))tests.add(p->RAW.contains(p.ext));
                else if(TYPES.contains(type))tests.add(p->p.ext.equals(type));
                else {
                    String digits=term.matches("\\d{4}([./-]\\d{2}){1,2}")?term.replaceAll("\\D",""):term;
                    tests.add(p->p.name.contains(term)||p.name.contains(digits)||(digits.length()>=4&&p.day.startsWith(digits)));
                }
            }
        }
        boolean matches(RestoreSearch photo){
            for(int i=0;i<tests.size();i++)if(!tests.get(i).test(photo))return false;
            return true;
        }
    }
}
