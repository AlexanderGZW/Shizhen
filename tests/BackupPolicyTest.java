package app.shizhen.lan;

public final class BackupPolicyTest {
    static void check(boolean condition){
        if(!condition)throw new AssertionError("Unexpected backup transition");
    }
    public static void main(String[] args){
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
            check(BackupPolicy.delay(false,false,failures)==delay);
        }
        check(BackupPolicy.delay(false,false,BackupPolicy.interruptions(failures,false))==BackupPolicy.NONE);
        check(BackupPolicy.delay(false,true,0)==12000);
        check(BackupPolicy.delay(true,true,1)==0);
        System.out.println("PASS | verify-only retries, bounded network backoff and coalesced backup actions");
    }
}
