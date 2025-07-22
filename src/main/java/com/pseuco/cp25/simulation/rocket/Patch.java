package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.List;

import com.pseuco.cp25.model.PersonInfo;
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
import com.pseuco.cp25.model.TraceEntry;
import com.pseuco.cp25.model.XY;
import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.validator.Validator;

public class Patch implements Runnable, Context {
    public final class Snapshot {
        public final Person[] people;

        public Snapshot(List<Person> personList) {
            this.people = personList.stream().map(p -> p.clone(null)).toArray(Person[]::new);
        }
    }

    public final int patchId;

    public final Rectangle realRect;
    public final Rectangle paddedRect;
    private final int k;

    private final Scenario scenario;
    private final Validator validator;
    private List<Person> population; 
    private List<Patch> neighbours;
    private int tick;

    public List<TraceEntry> traceEntries;

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect, Scenario scenario, Validator validator) {
        this.patchId = patchId;
        this.k = k;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario = scenario;
        this.validator = validator;
    }

    public void Setup(List<Person> population, List<Patch> neighbours) {
        this.population = population.stream().map(p -> p.clone(this)).toList();
        this.neighbours = neighbours;
        traceEntries = new ArrayList<>();
        tick = 0;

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
        while (tick < scenario.getTicks()) {
            validator.onPatchTick(tick, patchId);
            for (Person person : this.population) {
                // if this were a patch, the `onPersonTick` method should be called here
                validator.onPersonTick(tick, patchId, person.getId());
                person.tick();
            }

            // bust the ghosts of all persons
            this.population.stream().forEach(Person::bustGhost);

            // now compute how the infection spreads between the population
            for (int i = 0; i < this.population.size(); i++) {
                for (int j = i + 1; j < this.population.size(); j++) {
                    final Person iPerson = this.population.get(i);
                    final Person jPerson = this.population.get(j);
                    final XY iPosition = iPerson.getPosition();
                    final XY jPosition = jPerson.getPosition();
                    final int deltaX = Math.abs(iPosition.getX() - jPosition.getX());
                    final int deltaY = Math.abs(iPosition.getY() - jPosition.getY());
                    final int distance = deltaX + deltaY;
                    if (distance <= this.scenario.getParameters().getInfectionRadius()) {
                        if (iPerson.isInfectious() && iPerson.isCoughing() && jPerson.isBreathing()) {
                            jPerson.infect();
                        }
                        if (jPerson.isInfectious() && jPerson.isCoughing() && iPerson.isBreathing()) {
                            iPerson.infect();
                        }
                    }
                }
            }
            SaveTraceEntry();

            if ((tick + 1) % k == 0) {
                // Sync here
                
            }
            tick++;
        }
    }

    private void SaveTraceEntry() {
        // Get info of people inside our actual region
        List<PersonInfo> infos = population.stream()
                        .filter(p -> realRect.contains(p.getPosition()))
                        .map(Person::getInfo).toList();
        traceEntries.add(new TraceEntry(infos));
    }
}
