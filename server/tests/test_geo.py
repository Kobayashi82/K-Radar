from k_radar.geo import bearing_deg, distance_m


def test_malaga_london():
    d = distance_m(36.7213, -4.4214, 51.5072, -0.1276)
    assert 1_670_000 < d < 1_690_000
    b = bearing_deg(36.7213, -4.4214, 51.5072, -0.1276)
    assert 8 < b < 15


def test_cardinal_bearings():
    assert round(bearing_deg(0, 0, 1, 0)) == 0
    assert round(bearing_deg(0, 0, 0, 1)) == 90
    assert round(bearing_deg(1, 0, 0, 0)) == 180
    assert round(bearing_deg(0, 1, 0, 0)) == 270
