"""Clip every PMTiles input zoom by pixel centre, including padded MBTiles edges."""
import io
import math
import sqlite3
import numpy as np
from PIL import Image
from common import BBOX


def clip_tiles(path):
    radius = 6378137
    world = math.pi*radius
    west,east = [radius*math.radians(x) for x in [BBOX[0],BBOX[2]]]
    south,north = [radius*math.log(math.tan(math.pi/4+math.radians(y)/2)) for y in [BBOX[1],BBOX[3]]]
    with sqlite3.connect(path) as connection:
        for zoom,x,tms_y,raw in connection.execute('SELECT zoom_level,tile_column,tile_row,tile_data FROM tiles').fetchall():
            size = 256
            scale = world*2/(2**zoom*size)
            xx = -world+(x*size+np.arange(size)+.5)*scale
            yy = -world+(tms_y*size+size-np.arange(size)-.5)*scale
            inside = (xx[None,:]>=west)&(xx[None,:]<=east)&(yy[:,None]>=south)&(yy[:,None]<=north)
            rgba = np.array(Image.open(io.BytesIO(raw)).convert('RGBA'))
            rgba[~inside] = 0
            buffer = io.BytesIO()
            Image.fromarray(rgba).save(buffer,format='PNG',compress_level=9)
            connection.execute('UPDATE tiles SET tile_data=? WHERE zoom_level=? AND tile_column=? AND tile_row=?',
                               (buffer.getvalue(),zoom,x,tms_y))
        for key,value in {
            'bounds':','.join(map(str,BBOX)),
            'name':'Tasman aerial imagery 2024–2025; bounded Anchorage fixture',
            'attribution':'© Tasman District Council; Aerial Surveys; Toitū Te Whenua LINZ. CC BY 4.0. Cropped/reprojected aerial imagery.'
        }.items():
            connection.execute('DELETE FROM metadata WHERE name=?',(key,))
            connection.execute('INSERT INTO metadata(name,value) VALUES(?,?)',(key,value))
