package com.signet.client.vpn

import org.junit.Assert.*
import org.junit.Test

class ProbeConcurrencyTest {
    private fun capacity(available:Long,lowMemory:Boolean=false,automatic:Boolean=false,lowRam:Boolean=false,powerSave:Boolean=false)=
        ProbeConcurrency.limit(10,100,available,256L*1024*1024,8,lowRam,powerSave,automatic,lowMemory)
    @Test fun lowMemoryNeverStartsAnEightProcessBurst() {
        assertEquals(1,capacity(512L*1024*1024))
        assertEquals(1,capacity(8L*1024*1024*1024,lowMemory=true))
        assertEquals(1,capacity(-1))
        assertEquals(8,capacity(8L*1024*1024*1024))
    }
    @Test fun respectsEnergyCpuTargetAndUserLimits() {
        val plentiful=8L*1024*1024*1024
        assertEquals(2,capacity(plentiful,automatic=true))
        assertEquals(2,capacity(plentiful,lowRam=true))
        assertEquals(2,capacity(plentiful,powerSave=true))
        assertEquals(1,ProbeConcurrency.limit(8,1,plentiful,0,8,false,false,false,false))
        assertEquals(2,ProbeConcurrency.limit(8,100,plentiful,0,2,false,false,false,false))
        assertEquals(3,ProbeConcurrency.limit(3,100,plentiful,0,8,false,false,false,false))
    }
}
