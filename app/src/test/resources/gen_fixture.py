"""Writes OSRM v5 route responses (steps=true, geometries=geojson) for the JVM tests.

The geometry runs north along one meridian near Uster, so every distance in the tests is exact:
1 m of route = 1/111195 degree of latitude, as in Place.distance.
"""
import json
import sys

LON = 8.7200
LAT0 = 47.3400
M = 111195.0


def pt(meters, lon=LON):
    return [round(lon, 7), round(LAT0 + meters / M, 7)]


def line(a, b, every=50.0, lon=LON):
    out = [pt(a, lon)]
    m = a
    while m + every < b:
        m += every
        out.append(pt(m, lon))
    out.append(pt(b, lon))
    return out


def lanes(*spec):
    return [{"indications": ind, "valid": ok} for ind, ok in spec]


def step(a, b, mtype, modifier=None, name="", destinations=None, exit=None, lane=None, speed=14.0, lon=LON,
         before=0, after=0):
    maneuver = {"location": pt(a, lon), "bearing_before": before, "bearing_after": after, "type": mtype}
    if modifier:
        maneuver["modifier"] = modifier
    if exit is not None:
        maneuver["exit"] = exit
    inter = {"location": pt(a, lon), "bearings": [0, 180], "entry": [True, False], "out": 0}
    if lane:
        inter["lanes"] = lane
    s = {
        "geometry": {"type": "LineString", "coordinates": line(a, b, lon=lon) if b > a else [pt(a, lon), pt(a, lon)]},
        "maneuver": maneuver,
        "mode": "driving",
        "driving_side": "right",
        "name": name,
        "intersections": [inter],
        "weight": round((b - a) / speed, 1),
        "duration": round((b - a) / speed, 1),
        "distance": round(b - a, 1),
    }
    if destinations:
        s["destinations"] = destinations
    return s


def leg(steps, summary):
    return {"steps": steps, "summary": summary, "weight": sum(s["weight"] for s in steps),
            "duration": sum(s["duration"] for s in steps), "distance": sum(s["distance"] for s in steps)}


def route(legs):
    return {"legs": legs, "weight_name": "routability", "weight": sum(l["weight"] for l in legs),
            "duration": sum(l["duration"] for l in legs), "distance": sum(l["distance"] for l in legs)}


def waypoint(m, name):
    return {"hint": "", "distance": 1.2, "name": name, "location": pt(m)}


# Uster -> via -> Zurich: right turn with lanes, roundabout (2nd exit, leaving at 90 degrees: a
# quarter turn counter-clockwise), stop, on ramp,
# motorway, off ramp with lanes, left turn, arrival.
leg1 = leg([
    step(0, 300, "depart", name="Zentralstrasse"),
    step(300, 700, "turn", "right", name="Bahnhofstrasse",
         lane=lanes((["left"], False), (["straight"], False), (["right"], True))),
    step(700, 800, "roundabout", "right", name="Bahnhofstrasse", exit=2, before=0, after=60),
    step(800, 1000, "exit roundabout", "right", name="Industriestrasse", before=30, after=90),
    step(1000, 1000, "arrive", name="Industriestrasse"),
], "Bahnhofstrasse, Industriestrasse")
leg2 = leg([
    step(1000, 1200, "depart", name="Industriestrasse"),
    step(1200, 1500, "on ramp", "slight right", destinations="A53: Zürich, Rapperswil"),
    step(1500, 3500, "merge", "slight left", name="A53", speed=30.0),
    step(3500, 3800, "off ramp", "slight right", destinations="Zürich-Oerlikon",
         lane=lanes((["straight"], False), (["straight"], False), (["slight right"], True))),
    step(3800, 4200, "turn", "left", name="Thurgauerstrasse"),
    step(4200, 4200, "arrive", "right", name="Thurgauerstrasse"),
], "A53, Thurgauerstrasse")
via = {"code": "Ok", "routes": [route([leg1, leg2])],
       "waypoints": [waypoint(0, "Zentralstrasse"), waypoint(1000, "Industriestrasse"), waypoint(4200, "Thurgauerstrasse")]}


def simple(length, speed, lon, summary):
    return route([leg([
        step(0, length / 2, "depart", name="Zentralstrasse", speed=speed, lon=lon),
        step(length / 2, length, "turn", "left", name=summary, speed=speed, lon=lon),
        step(length, length, "arrive", name=summary, lon=lon),
    ], summary)])


# Four alternatives: the parser keeps the first three and sorts them by time.
alternatives = {"code": "Ok", "routes": [
    simple(3000, 15.0, LON, "Ackerstrasse"),
    simple(2800, 20.0, LON + 0.004, "Seestrasse"),
    simple(3200, 10.0, LON + 0.008, "Bergstrasse"),
    simple(2900, 30.0, LON + 0.012, "Ignorata"),
], "waypoints": [waypoint(0, "Zentralstrasse"), waypoint(3000, "Ackerstrasse")]}

out = sys.argv[1]
with open(f"{out}/osrm-via.json", "w") as f:
    json.dump(via, f, ensure_ascii=False, indent=1)
with open(f"{out}/osrm-alternatives.json", "w") as f:
    json.dump(alternatives, f, ensure_ascii=False, indent=1)
