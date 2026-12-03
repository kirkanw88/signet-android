package com.signet.client.vpn

/** Each isolated native worker needs headroom beyond its Java heap. Conservative budget, not a measured RSS claim. */
internal object ProbeConcurrency {
    private const val HEADROOM_PER_WORKER=256L*1024*1024
    fun limit(requested:Int,targets:Int,availableBytes:Long,thresholdBytes:Long,cpuCount:Int,
        lowRam:Boolean,powerSave:Boolean,automatic:Boolean,lowMemory:Boolean):Int {
        val memory=((availableBytes.coerceAtLeast(0)-thresholdBytes.coerceAtLeast(0)).coerceAtLeast(0)/HEADROOM_PER_WORKER).coerceIn(1,8).toInt()
        val energy=if(lowMemory)1 else if(lowRam||powerSave||automatic)2 else 8
        return minOf(requested.coerceAtLeast(1),targets.coerceAtLeast(1),memory,cpuCount.coerceIn(1,8),energy)
    }
}
