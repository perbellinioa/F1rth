package app.f1rth.core;

import java.util.concurrent.*;

/** One outstanding liveness lease; an early PONG or old timer cannot expire a new generation. */
public final class HeartbeatWatch implements AutoCloseable {
    private long generation;
    private boolean pending, stopped;
    private ScheduledFuture<?> deadline;
    public synchronized long begin() {
        if(stopped || pending)return 0;
        pending=true; return ++generation;
    }
    public synchronized void arm(long ticket,ScheduledExecutorService scheduler,long delay,TimeUnit unit,Runnable expired) {
        if(stopped || !pending || ticket!=generation)return;
        deadline=scheduler.schedule(() -> {
            boolean fire;
            synchronized(this) { fire=!stopped && pending && ticket==generation; if(fire)pending=false; }
            if(fire)expired.run();
        },delay,unit);
    }
    public synchronized void acknowledged() {
        pending=false;
        if(deadline!=null)deadline.cancel(false);
        deadline=null;
    }
    @Override public synchronized void close() { stopped=true; acknowledged(); }
}
