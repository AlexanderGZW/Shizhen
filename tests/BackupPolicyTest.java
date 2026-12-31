package app.shizhen.lan;

public final class BackupPolicyTest {
    static void check(boolean condition){
        if(!condition)throw new AssertionError("Unexpected backup transition");
    }
    public static void main(String[] args){
        check(BackupPolicy.checkOnly(true,false,false));   // initial explicit audit
        check(BackupPolicy.checkOnly(false,true,false));   // retry or next page
        check(BackupPolicy.checkOnly(true,true,false));    // explicit restart
        check(!BackupPolicy.checkOnly(false,true,true));   // confirmed repair
        check(!BackupPolicy.checkOnly(false,false,false)); // ordinary backup
        check(BackupPolicy.checkOnly(true,true,true));     // mixed legacy flags
        for(String state:new String[]{"audit","probe"}){
            String next=state;
            for(int i=0;i<10;i++){
                next=BackupPolicy.afterFailure(next,true);
                check(next.equals(state)&&BackupPolicy.verifyOnly(next));
            }
            check("error".equals(BackupPolicy.afterFailure(next,false)));
        }
        for(String state:new String[]{"pending","sending","retry"}){
            check(!BackupPolicy.verifyOnly(state));
            check("retry".equals(BackupPolicy.afterFailure(state,true)));
            check("error".equals(BackupPolicy.afterFailure(state,false)));
        }
        check(!BackupPolicy.shouldFollowUp(false,false));
        check(BackupPolicy.shouldFollowUp(true,false)&&BackupPolicy.shouldFollowUp(false,true));
        int failures=0;
        for(long delay:new long[]{60000,120000,240000,480000,-1,-1}){
            failures=BackupPolicy.interruptions(failures,true);
            check(BackupPolicy.delay(false,false,failures,8000,1000)==delay);
        }
        check(BackupPolicy.delay(false,false,BackupPolicy.interruptions(failures,false),0,1000)==BackupPolicy.NONE);
        check(BackupPolicy.delay(false,true,0,61000,1000)==12000);
        check(BackupPolicy.delay(true,true,1,61000,1000)==0);
        check(BackupPolicy.delay(false,false,0,61000,1000)==60000);
        check(BackupPolicy.delay(false,false,0,61000,54000)==12000);
        check(BackupPolicy.delay(false,false,0,61000,61001)==12000);
        check(BackupPolicy.delay(false,false,0,901000,1000)==BackupPolicy.NONE);
        System.out.println("PASS | verify-only retries, file retry deadlines, bounded network backoff and coalesced backup actions");
    }
}
