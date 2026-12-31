package app.shizhen.lan;

public class RestoreSearchTest {
    public static void main(String[] args){
        RestoreSearch photo=new RestoreSearch("雪山_42.NEF",20250503);
        for(String q:new String[]{"", "雪山 raw","2025-05 .nef","20250503 42","2025/05/03"})
            if(!new RestoreSearch.Query(q).matches(photo))throw new AssertionError(q);
        for(String q:new String[]{".raw","2025-05-04","jpg","雪山 heic","9"})
            if(new RestoreSearch.Query(q).matches(photo))throw new AssertionError(q);
        if(new RestoreSearch.Query("raw").matches(new RestoreSearch("raw.JPG",0)))throw new AssertionError();
        if(!new RestoreSearch.Query("2025-05 heic").matches(new RestoreSearch("IMG_20250506.HEIC",0)))throw new AssertionError();
        System.out.println("PASS | Android restore filters");
    }
}
