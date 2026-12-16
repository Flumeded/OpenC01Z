"""Replay the factory 101 routing-table routines in Ghidra."""
from replay_factory import replay


if __name__ == "__main__":
    replay("C01ZRoutingTable.java", "PASS factory routing table")
