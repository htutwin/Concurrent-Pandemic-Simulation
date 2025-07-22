package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.List;

import com.pseuco.cp25.model.PersonInfo;
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
import com.pseuco.cp25.model.TraceEntry;
import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;

public class Patch implements Runnable, Context {
    public final int patchId;

    public final Rectangle realRect;
    public final Rectangle paddedRect;

    private final Scenario scenario;
    private List<Person> population; 
    private List<Patch> neighbours;

    public List<TraceEntry> traceEntries;

    public Patch(int patchId, Rectangle realRect, Rectangle paddedRect, Scenario scenario) {
        this.patchId = patchId;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario = scenario;
    }

    public void Setup(List<Person> population, List<Patch> neighbours) {
        this.population = population.stream().map(p -> p.clone(this)).toList();
        this.neighbours = neighbours;
        traceEntries = new ArrayList<>();

        // Create zero trace
        SaveTraceEntry();
    }

    @Override
    public Rectangle getGrid() {
        return scenario.getGrid();
    }

    @Override
    public List<Rectangle> getObstacles() {
        return scenario.getObstacles();
    }

    @Override
    public List<Person> getPopulation() {
        return population;
    }

    @Override
    public void run() {
        // TODO Auto-generated method stub
        throw new UnsupportedOperationException("Unimplemented method 'run'");
    }

    private void SaveTraceEntry() {
        // Get info of people inside our actual region
        List<PersonInfo> infos = population.stream()
                        .filter(p -> realRect.contains(p.getPosition()))
                        .map(Person::getInfo).toList();
        traceEntries.add(new TraceEntry(infos));
    }
}
