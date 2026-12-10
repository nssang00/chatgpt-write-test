"""Smoke test real MediaPipe inference on the public scikit-image sample."""
import json
import numpy as np
import cv2
import mediapipe as mp
from mediapipe.tasks import python
from mediapipe.tasks.python import vision
from skimage import data
from head_pose import from_landmarks
from pathlib import Path
im=data.astronaut()
h,w=im.shape[:2]
opts=vision.FaceLandmarkerOptions(base_options=python.BaseOptions(model_asset_path="face_landmarker.task"),num_faces=1)
with vision.FaceLandmarker.create_from_options(opts) as lm:
    result=lm.detect(mp.Image(image_format=mp.ImageFormat.SRGB,data=np.ascontiguousarray(im)))
if not result.face_landmarks: raise RuntimeError("No landmarks")
pts=np.array([[p.x*w,p.y*h,p.z*w] for p in result.face_landmarks[0]])
assert len(pts)>=468 and np.isfinite(pts).all()
pose=from_landmarks(pts[:,:2],w,h)
print(json.dumps({"landmarks":len(pts),"image_size":[w,h],"pose":pose},indent=2))
