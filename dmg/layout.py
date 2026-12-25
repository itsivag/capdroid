#!/usr/bin/env python3
"""Make dmg/DS_Store, which tells the Finder how to show the disk image. Only needed to change that. Needs: pip install ds_store"""
from pathlib import Path

from ds_store import DSStore

with DSStore.open(str(Path(__file__).with_name("DS_Store")), "w+") as store:
    store["."]["vSrn"] = ("long", 1)
    store["."]["bwsp"] = {"WindowBounds": "{{200, 200}, {600, 420}}", "ShowToolbar": False, "ShowStatusBar": False, "ShowPathbar": False,
                          "ShowSidebar": False, "ShowTabView": False, "ContainerShowSidebar": False, "PreviewPaneVisibility": False, "SidebarWidth": 0}
    store["."]["icvp"] = {"viewOptionsVersion": 1, "backgroundType": 0, "backgroundColorRed": 1.0, "backgroundColorGreen": 1.0,
                          "backgroundColorBlue": 1.0, "gridOffsetX": 0.0, "gridOffsetY": 0.0, "gridSpacing": 100.0, "arrangeBy": "none",
                          "showIconPreview": False, "showItemInfo": False, "labelOnBottom": True, "textSize": 13.0, "iconSize": 112.0,
                          "scrollPositionX": 0.0, "scrollPositionY": 0.0}
    store["CapDroid.app"]["Iloc"] = (160, 130)
    store["Applications"]["Iloc"] = (440, 130)
    store["Read Me First.txt"]["Iloc"] = (300, 300)
