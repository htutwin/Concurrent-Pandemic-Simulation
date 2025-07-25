package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.List;

import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.simulation.common.Person;

public class PatchChannel {
    private List<Person> people = new ArrayList<>();
    private final Patch toPatch;
    private final Rectangle rect;
    private boolean hasData = false;

    public PatchChannel(Patch toPatch, Rectangle rect) {
        this.toPatch = toPatch;
        this.rect = rect;
    }    
    
    public synchronized void put(List<Person> people) throws InterruptedException {
        while (hasData) {
            wait();
        }
        
        this.people = people;
        this.hasData = true;
        notifyAll();
    }
    
    public synchronized List<Person> get() throws InterruptedException {
        while (!hasData) {
            wait();
        }
        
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