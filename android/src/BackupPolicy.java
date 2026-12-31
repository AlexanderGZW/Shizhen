package app.shizhen.lan;

// JobScheduler intervals are lower bounds. Keep one delayed retry alongside
// the periodic job; never loop on a bad certificate or a revoked directory.
final class BackupPolicy {
    static final long NONE=-1;
    static final int MAX_INTERRUPTS=5;

    static long delay(boolean requested,boolean more,int interruptions){
        if(requested)return 0;
        if(more)return 12000;
        if(interruptions<=0||interruptions>=MAX_INTERRUPTS)return NONE;
        return 60000L << (interruptions-1);
    }
    // The request is consumed once, but its read-only mode must survive
    // a new JobService, process restart, network loss or another batch.
    static boolean checkOnly(boolean requested,boolean inProgress,boolean repair){
        return requested||(inProgress&&!repair);
    }
    static boolean verifyOnly(String state){
        return "audit".equals(state)||"probe".equals(state);
    }
    static String afterFailure(String state,boolean temporary){
        if(!temporary)return "error";
        // CHECK must never silently become OPEN, even after a read error.
        return verifyOnly(state)?state:"retry";
    }
    static int interruptions(int previous,boolean interrupted){
        if(!interrupted)return 0;
        return Math.min(MAX_INTERRUPTS,previous+1);
    }
    static boolean shouldFollowUp(boolean audit,boolean repair){
        return audit||repair;
    }
}
