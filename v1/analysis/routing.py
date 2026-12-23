"""Decide the next tool-loop action from counters only. No workbook data."""
from typing import TypedDict
from langgraph.graph import StateGraph, START, END


class Progress(TypedDict):
    repeated: int
    stalled: int
    action: str


def route(state: Progress):
    if state["stalled"] >= 5:
        return "pause"
    if state["repeated"] >= 3:
        return "switch"
    return "continue"


def build():
    graph = StateGraph(Progress)
    graph.add_node("assess", lambda state: {"action": route(state)})
    graph.add_edge(START, "assess")
    graph.add_edge("assess", END)
    return graph.compile()


policy = build()
