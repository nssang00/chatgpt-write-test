"""Pose estimation from six real landmarks; same v1.4 CPU reference."""
import numpy as np
import cv2
IDS=(1,152,33,263,61,291)
CANONICAL=np.array([[0,0,0],[0,-63,-12],[-43,32,-26],[43,32,-26],[-28,-28,-20],[28,-28,-20]],np.float64)
D=np.diag([1.,-1.,-1.])
def camera_matrix(w,h):
 f=float(max(w,h))
 return np.array([[f,0,(w-1)/2],[0,f,(h-1)/2],[0,0,1.]],np.float64)
def rotation(yaw,pitch,roll):
 y,p,r=np.radians([yaw,pitch,roll])
 Ry=np.array([[np.cos(y),0,np.sin(y)],[0,1,0],[-np.sin(y),0,np.cos(y)]])
 Rx=np.array([[1,0,0],[0,np.cos(p),-np.sin(p)],[0,np.sin(p),np.cos(p)]])
 Rz=np.array([[np.cos(r),-np.sin(r),0],[np.sin(r),np.cos(r),0],[0,0,1]])
 return Rz@Rx@Ry
def project_fixture(w,h,angles):
 Rcv=D@rotation(*angles)@D
 r,_=cv2.Rodrigues(Rcv)
 q,_=cv2.projectPoints(CANONICAL@D,r,np.array([0.,0.,450.]),camera_matrix(w,h),None)
 return q.reshape(-1,2)
def estimate_pose(points,w,h):
 q=np.asarray(points,np.float64)
 if q.shape!=(6,2) or not np.isfinite(q).all():raise ValueError("six finite landmarks required")
 K=camera_matrix(w,h)
 ok,r,t=cv2.solvePnP(CANONICAL@D,q,K,None,flags=cv2.SOLVEPNP_ITERATIVE)
 if not ok or t[2,0]<=0:raise ValueError("pose fit failed")
 fit,_=cv2.projectPoints(CANONICAL@D,r,t,K,None)
 error=float(np.sqrt(np.mean(np.sum((fit.reshape(-1,2)-q)**2,axis=1))))
 R=D@cv2.Rodrigues(r)[0]@D
 yaw=np.degrees(np.arctan2(-R[2,0],R[2,2]))
 pitch=np.degrees(np.arcsin(np.clip(R[2,1],-1,1)))
 roll=np.degrees(np.arctan2(-R[0,1],R[1,1]))
 eye=float(np.linalg.norm(q[3]-q[2]))
 if eye<8 or error>eye*.15 or abs(yaw)>80 or abs(pitch)>70:raise ValueError("unreliable pose")
 return dict(yaw=float(yaw),pitch=float(pitch),roll=float(roll),reprojection_px=error)
def from_landmarks(pts,w,h):
 return estimate_pose(np.asarray(pts)[list(IDS)],w,h)
if __name__=="__main__":
 for a in [(0,0,0),(-35,12,8),(32,-16,-12),(10,25,30)]:
  p=estimate_pose(project_fixture(640,480,a),640,480)
  np.testing.assert_allclose([p[k] for k in ("yaw","pitch","roll")],a,atol=.01)
 print("PASS synthetic pose regression")
