ARC-SIM CFD case: 2D axisymmetric wedge (5 degrees) of the ARC-SIM mesh

Body length 0.7350 m, reference diameter 0.0660 m, reference area 3.421194e-03 m^2.
Freestream 50.00 m/s, nu 1.466e-05 m^2/s, Re_L 2.507e+06. Turbulence: Spalart-Allmaras.

Run with OpenFOAM (v1912 or later):
    simpleFoam  (checkMesh first if you like)

Force coefficients use Aref = full reference area x 5/360, so Cd matches the whole body.
The ARC-SIM CFD tab can also open this folder and run its built-in solver on the same files.
