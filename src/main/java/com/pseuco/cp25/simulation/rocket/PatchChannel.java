package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.List;

import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.simulation.common.Person;

/* Concurrent communication channel between two patches
 * Essentially similar to a blocking queue of size 1
 */
public class PatchChannel {
    // Synchronized data
    private List<Person> people = new ArrayList<>();

    // Patch information
    private final Patch toPatch;
    private final Rectangle rect;

    private boolean hasData = false;

    public PatchChannel(Patch toPatch, Rectangle rect) {
        this.toPatch = toPatch;
        this.rect = rect;
    }    
    
    public synchronized void put(List<Person> people) throws InterruptedException {
        // Block if we have data already, wait until the data has been taken out
        while (hasData) {
            wait();
        }
        
        // Store the data and notify the threads after
        this.people = people;
        this.hasData = true;
        notifyAll();
    }
    
    public synchronized List<Person> get() throws InterruptedException {
        // Block until data is available
        while (!hasData) {
            wait();
        }
        
        // Return data and notify threads
        var result = this.people;
        this.people = null;
        this.hasData = false;
        notifyAll();
        return result;
    }

    public Patch getPatch() {
        return toPatch;
    }

    public Rectangle getRect() {
        return rect;
    }
}